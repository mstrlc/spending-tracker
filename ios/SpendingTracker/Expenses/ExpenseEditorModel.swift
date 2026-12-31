import Foundation
import Observation
import Shared

/**
 * Adds or edits one expense. An update replaces the whole expense on the server, so everything the form doesn't show
 * (trip, original currency, refund link, debt switch) is sent back as it was. Expenses with lines or a split of their own
 * are only shown, and one paid in another currency keeps its amount: those are the web's to edit.
 */
@Observable
final class ExpenseEditorModel {
    struct Fields: Equatable {
        var day: Day
        /** Without a sign; `isRefund` says which way the money went, as the number pad has no minus. */
        var amount: String
        var isRefund: Bool
        var merchant: String
        var categoryId: String?
        var accountId: String?
        /** Whose expense it is; nil for joint. */
        var ownerId: String?
        var notes: String
    }

    var fields: Fields
    private(set) var isSaving = false
    private(set) var error: String?
    /** The expense as last read from the server; nil for a new one. */
    private(set) var expense: Expense?

    let household: Household
    let members: [Member]
    @ObservationIgnored private let content: ExpensesModel.Content
    @ObservationIgnored private let list: ExpensesModel
    @ObservationIgnored private var original: Fields
    /** For a new expense, whose it is follows the account until someone picks it, like on the web. */
    @ObservationIgnored private var hasPickedOwner: Bool

    init(expense: Expense?, content: ExpensesModel.Content, list: ExpensesModel, today: Day = .today) {
        let fields = expense.map { Self.fields(of: $0, currency: list.household.currency) } ?? Fields(
            day: today.inMonth == content.month ? today : content.month.firstDay,
            amount: "", isRefund: false, merchant: "", categoryId: nil, accountId: nil, ownerId: nil, notes: ""
        )
        self.expense = expense
        self.content = content
        self.list = list
        self.fields = fields
        original = fields
        hasPickedOwner = expense != nil
        household = list.household
        members = content.members
    }

    private static func fields(of expense: Expense, currency: String) -> Fields {
        Fields(
            day: Day(expense.date), amount: Money.inputText(abs(expense.amountMinor), currency), isRefund: expense.isRefund,
            merchant: expense.merchant, categoryId: expense.categoryId, accountId: expense.accountId, ownerId: expense.paidByUserId,
            notes: expense.notes
        )
    }

    var isNew: Bool { expense == nil }
    var isReadOnly: Bool { expense?.isSplit ?? false }
    var isAmountLocked: Bool { expense?.originalCurrency != nil }
    var hasChanges: Bool { fields != original }
    var canSave: Bool { !isSaving && !isReadOnly && hasChanges && !fields.amount.isEmpty }
    /** Saving would make a linked refund an ordinary expense, which can't keep its link. */
    var losesRefundLink: Bool { expense?.refundOfId != nil && !fields.isRefund }

    /** Spending categories in use, plus the one this expense already has. */
    var categories: [Shared.Category] {
        content.categories.filter { ($0.kind != .income && !$0.archived) || $0.id == expense?.categoryId }
    }

    /** Open accounts, plus the one this expense already has. */
    var accounts: [Account] {
        content.accounts.filter { $0.status == .active || $0.id == expense?.accountId }
    }

    var allCategories: [Shared.Category] { content.categories }

    func categoryName(_ id: String?) -> String { content.categories.name(of: id) }

    func pickAccount(_ id: String?) {
        fields.accountId = id
        if !hasPickedOwner { fields.ownerId = content.accounts.first { $0.id == id }?.ownerUserId }
    }

    func pickOwner(_ id: String?) {
        hasPickedOwner = true
        fields.ownerId = id
    }

    /** Whether it was saved and the editor can close. */
    func save() async -> Bool {
        guard canSave else { return false }
        guard let amount = amountMinor else {
            error = "Enter an amount like \(Money.inputText(12_990, household.currency))."
            return false
        }
        isSaving = true
        error = nil
        defer { isSaving = false }
        do {
            let backend = list.session.backend
            let input = input(amountMinor: amount)
            let saved = if let expense {
                try await backend.updateExpense(householdId: household.id, id: expense.id, input: input)
            } else {
                try await backend.createExpense(householdId: household.id, input: input)
            }
            list.upsert(saved)
            // The refunded expense shows how much came back, which only the server adds up.
            if expense?.refundOfId != nil || saved.refundOfId != nil { Task { await list.load() } }
            return true
        } catch let failure as ApiFailure where failure.isVersionConflict {
            await reload()
        } catch {
            self.error = list.session.message(for: error, fallback: "Could not save the expense.")
        }
        return false
    }

    /** Deletes with the list's undo. */
    func delete() {
        if let expense { list.delete(expense) }
    }

    private var amountMinor: Int64? {
        if isAmountLocked { return expense?.amountMinor }
        guard let parsed = Money.parse(fields.amount, household.currency), parsed != 0 else { return nil }
        // A minus from a hardware keyboard means a refund too.
        return fields.isRefund ? -abs(parsed) : parsed
    }

    private func input(amountMinor: Int64) -> ExpenseInput {
        ExpenseInput(
            date: fields.day.shared, amountMinor: amountMinor,
            merchant: fields.merchant.trimmingCharacters(in: .whitespacesAndNewlines),
            categoryId: fields.categoryId, accountId: fields.accountId, paidByUserId: fields.ownerId,
            notes: fields.notes.trimmingCharacters(in: .whitespacesAndNewlines),
            version: expense.map { KotlinInt(int: $0.version) },
            // Not on the form: kept as they were. Lines and a split aren't here because such expenses are read-only.
            tripId: expense?.tripId, originalAmountMinor: expense?.originalAmountMinor, originalCurrency: expense?.originalCurrency,
            split: nil, createsDebt: expense?.createsDebt ?? true, lines: [],
            refundOfId: amountMinor < 0 ? expense?.refundOfId : nil, bankRows: []
        )
    }

    /** After a conflict: shows the expense as it is now, so saving again is a decision about that version. */
    private func reload() async {
        guard let expense else { return }
        do {
            let month = Day(expense.date).inMonth
            let current = try await list.session.backend.expenses(householdId: household.id, month: month)
            guard let latest = current.first(where: { $0.id == expense.id }) else {
                error = "This expense was moved to another month or deleted on another device."
                return
            }
            list.upsert(latest)
            self.expense = latest
            fields = Self.fields(of: latest, currency: household.currency)
            original = fields
            error = "Changed on another device. This is the latest version; make your change again."
        } catch {
            self.error = list.session.message(for: error, fallback: "Could not load the expense.")
        }
    }
}
