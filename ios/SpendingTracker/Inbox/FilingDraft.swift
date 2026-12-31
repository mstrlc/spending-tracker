import Foundation
import Shared

/**
 * What one Inbox item will become, filled in from the server's suggestion the way the web's forms are
 * (`web/src/inbox/drafts.ts`). Confirming in the list files it as it is; the review sheet edits it first.
 */
struct FilingDraft: Equatable {
    enum Kind: CaseIterable {
        /** Money out is spending, money in a refund. */
        case expense, income, deduction, transfer, settlement, contribution, skip
    }

    /** One part of a split expense. */
    struct Part: Equatable, Identifiable {
        var id = UUID()
        /** Without a sign: every part goes the way the row does. */
        var amount: String
        var categoryId: String?
        var ownerId: String?
        var notes = ""
    }

    enum OtherSide: Hashable {
        case row(String)
        case account(String)
    }

    /** Days a side from an account the bank reports may take to arrive (the web's `WAIT_DAYS`). */
    static let waitDays = 7

    let row: BankRow
    /** The pending row that is the other side of the same move of money. */
    private(set) var pair: BankRow?

    var kind: Kind
    var merchant = ""
    var categoryId: String?
    /** Whose expense it is; nil for joint. */
    var ownerId: String?
    var notes = ""
    /** Empty unless split. */
    var parts: [Part] = []
    var refundOfId: String?
    var source = ""
    var incomeCategoryId: String?
    var recipientId: String?
    var incomeNotes = ""
    var otherSide: OtherSide?
    var fromId: String?
    var toId: String?
    var assetId: String?
    var reason = ""
    /** Reasons to pick instead of typing one: the row's own first, when it has one. */
    var skipReasons: [String] {
        let usual = ["Between own accounts", "Paid back", "Cancelled payment", "Not ours"]
        return (reason.isEmpty ? [] : [reason]) + usual.filter { $0 != reason }
    }

    private let currency: String
    let content: InboxModel.Content

    init(row: BankRow, pair: BankRow?, content: InboxModel.Content, currency: String) {
        self.row = row
        self.pair = pair
        self.content = content
        self.currency = currency
        let suggestion = row.suggestion
        kind = Self.suggestedKind(row)

        let refunded = row.amountMinor > 0 ? suggestion?.refundCandidates.first : nil
        merchant = refunded.map(\.label).flatMap { $0.isEmpty ? nil : $0 } ?? suggestion?.merchant ?? ""
        refundOfId = refunded?.id
        categoryId = suggestion?.categoryId
        ownerId = suggestion == nil ? content.owner(of: row.accountId) : suggestion?.paidByUserId
        if let draft = row.draft { fill(from: draft) }

        source = suggestion?.incomeSource ?? ""
        incomeCategoryId = suggestion?.categoryId
        // A rule names whose it is, and so does the deduction a past row like this became.
        let namesRecipient = suggestion?.ruleId != nil || kind == .deduction
        recipientId = namesRecipient ? suggestion?.paidByUserId : content.owner(of: row.accountId)
        incomeNotes = suggestion?.notes ?? ""

        otherSide = pair.map { .row($0.id) } ?? suggestion?.transferAccountId.map { .account($0) }
        let (out, into) = row.amountMinor < 0 ? (row, pair) : (pair, row)
        fromId = out.flatMap { content.owner(of: $0.accountId) } ?? suggestion?.settleFromUserId
        toId = into.flatMap { content.owner(of: $0.accountId) } ?? suggestion?.settleToUserId
        assetId = suggestion?.assetId
        // The reader's hint often is the reason, such as "Between members' accounts".
        reason = suggestion?.skipReason ?? (row.amountMinor == 0 ? "No money moved" : row.hint.replacingOccurrences(of: "Old app: ", with: ""))
    }

    /** The expense prepared ahead for the row, from an e-shop order's email say. */
    private mutating func fill(from draft: SplitDraft) {
        if !draft.merchant.isEmpty { merchant = draft.merchant }
        let single = draft.lines.count == 1 ? draft.lines[0] : nil
        // Without parts, what a single line says was bought has nowhere to go but the notes.
        var texts = [draft.source]
        for text in [single?.notes ?? "", draft.notes] where !texts.contains(text) { texts.append(text) }
        notes = texts.filter { !$0.isEmpty }.joined(separator: " · ")
        if let single {
            categoryId = single.categoryId ?? categoryId
            ownerId = single.paidByUserId
        } else {
            parts = draft.lines.map {
                Part(amount: Money.inputText(abs($0.amountMinor), currency), categoryId: $0.categoryId, ownerId: $0.paidByUserId, notes: $0.notes)
            }
        }
    }

    static func suggestedKind(_ row: BankRow) -> Kind {
        // A prepared expense wins over whatever the guess was.
        if row.draft != nil { return .expense }
        guard row.amountMinor != 0 else { return .skip }
        guard let suggestion = row.suggestion else { return .expense }
        if suggestion.skipReason != nil { return .skip }
        return switch suggestion.record {
        case .expense: .expense
        case .income: suggestion.incomeKind == .deduction ? .deduction : .income
        case .transfer: .transfer
        case .settlement: .settlement
        case .contribution: .contribution
        }
    }

    // MARK: Amounts

    /** What the row moved in the household's currency, money in positive; nil without an exchange rate for its day. */
    var movedMinor: Int64? {
        if row.currency == currency { return row.amountMinor }
        // The suggestion's sign depends on what it suggests, the row's doesn't.
        return row.suggestion?.amountMinor.map { row.amountMinor < 0 ? -abs($0.int64Value) : abs($0.int64Value) }
    }

    /** Tax the bank kept from interest: the income is what it was before that. */
    private var withheldTax: Int64? {
        kind == .income ? row.suggestion?.withheldTaxMinor?.int64Value : nil
    }

    /** What's still to put in parts, negative when they add up to too much; nil while an amount can't be read. */
    var unsplitMinor: Int64? {
        guard let movedMinor else { return nil }
        var left = abs(movedMinor)
        for part in parts where !part.amount.isEmpty {
            guard let amount = Money.parse(part.amount, currency), amount > 0 else { return nil }
            left -= amount
        }
        return left
    }

    // MARK: Editing

    /** Starts a split with everything in the first part, or adds a part with what's left. */
    mutating func addPart() {
        if parts.isEmpty, let movedMinor {
            parts = [
                Part(amount: Money.inputText(abs(movedMinor), currency), categoryId: categoryId, ownerId: ownerId),
                Part(amount: "", ownerId: ownerId),
            ]
        } else {
            let left = max(unsplitMinor ?? 0, 0)
            parts.append(Part(amount: left == 0 ? "" : Money.inputText(left, currency), ownerId: ownerId))
        }
    }

    /** With one part left there's no split any more. */
    mutating func removeParts(at offsets: IndexSet) {
        parts = parts.enumerated().filter { !offsets.contains($0.offset) }.map(\.element)
        if parts.count == 1 {
            categoryId = parts[0].categoryId
            ownerId = parts[0].ownerId
            parts = []
        }
    }

    mutating func pickRefunded(_ id: String?) {
        refundOfId = id
        if let label = row.suggestion?.refundCandidates.first(where: { $0.id == id })?.label, !label.isEmpty { merchant = label }
    }

    mutating func pickOtherSide(_ side: OtherSide?) {
        otherSide = side
        pair = if case .row(let id) = side { content.rows.first { $0.id == id } } else { nil }
    }

    /** The two rows have nothing to do with each other: decide about the first alone. */
    mutating func unpair() {
        pickOtherSide(nil)
        kind = .expense
    }

    // MARK: Filing

    /** The rows it takes out of the Inbox. */
    var rows: [BankRow] {
        switch kind {
        case .transfer, .settlement, .skip: [row] + (pair.map { [$0] } ?? [])
        case .expense, .income, .deduction, .contribution: [row]
        }
    }

    /** Both sides are here and say the same amount, so there's nothing to decide. */
    var isExactTransfer: Bool {
        guard kind == .transfer, let pair else { return false }
        return row.amountMinor != 0 && row.amountMinor == -pair.amountMinor && row.currency == pair.currency
    }

    /** What's missing or wrong, so that it can't be filed at all. */
    var problem: String? {
        switch kind {
        case .expense, .income, .deduction:
            guard let movedMinor else { return "No exchange rate for that day yet" }
            if movedMinor == 0 { return "No money moved" }
            if kind == .expense, !parts.isEmpty {
                guard let unsplitMinor else { return "Every part needs an amount" }
                if unsplitMinor == 0, parts.contains(where: { $0.amount.isEmpty }) { return "Every part needs an amount" }
                if unsplitMinor > 0 { return "\(Money.format(unsplitMinor, currency)) left to split" }
                if unsplitMinor < 0 { return "The parts are \(Money.format(-unsplitMinor, currency)) too much" }
            }
            return nil
        case .transfer:
            return otherSide == nil ? "Which account is the other side?" : nil
        case .settlement:
            if fromId == nil || toId == nil { return "Who paid whom?" }
            return fromId == toId ? "Someone can't pay themselves back" : nil
        case .contribution:
            return assetId == nil ? "Which investment?" : nil
        case .skip:
            return trimmed(reason).isEmpty ? "Say why it's skipped" : nil
        }
    }

    /** What a person should look at first, although it could be filed; nil when one tap is enough. */
    var doubt: String? {
        if let duplicate = row.suggestion?.duplicates.first, kind != .transfer, kind != .skip {
            return "Looks like \(duplicate.label.isEmpty ? "one" : duplicate.label) you already entered"
        }
        switch kind {
        case .expense:
            if (row.suggestion?.refundCandidates.count ?? 0) > 1, row.amountMinor > 0 { return "Which expense does it refund?" }
            let uncategorized = parts.isEmpty ? categoryId == nil : parts.contains { $0.categoryId == nil }
            // A linked refund counts in the category of what it refunds.
            if uncategorized, row.amountMinor < 0 || refundOfId == nil { return "Needs a category" }
            return trimmed(merchant).isEmpty ? "Needs a merchant" : nil
        case .income:
            if let refunded = row.suggestion?.refundCandidates.first, row.amountMinor > 0 {
                return "Income, or a refund\(refunded.label.isEmpty ? "" : " of \(refunded.label)")?"
            }
            return trimmed(source).isEmpty ? "Who paid it?" : incomeCategoryId == nil ? "Needs a category" : nil
        case .deduction:
            return trimmed(source).isEmpty ? "Who took it?" : nil
        case .transfer:
            if pair != nil { return isExactTransfer ? nil : "The two sides differ" }
            // The same money may still arrive as a row of its own, and would then be left over.
            if case .account(let id) = otherSide, content.readAccountIds.contains(id) { return "The other side hasn't come" }
            return nil
        case .settlement, .contribution, .skip:
            return nil
        }
    }

    /** Its other side should come from a bank in the next days, so there's nothing to do yet. */
    func isWaiting(today: Day = .today) -> Bool {
        guard kind == .transfer, pair == nil, row.suggestion?.transferCandidates.isEmpty ?? true,
              case .account(let id) = otherSide, content.readAccountIds.contains(id) else { return false }
        let days = Calendar(identifier: .gregorian).dateComponents([.day], from: Day(row.date).date(), to: today.date()).day ?? 0
        return days <= Self.waitDays
    }

    /** What to ask the server for; nil while there's a `problem`. */
    var filing: Filing? {
        guard problem == nil else { return nil }
        switch kind {
        case .expense: return movedMinor.map { .expense(expense(amountMinor: -$0)) }
        case .income, .deduction: return movedMinor.map { .income(income(movedMinor: $0)) }
        case .transfer:
            if case .account(let id) = otherSide { return .transfer(otherAccountId: id) }
            return .transfer(otherAccountId: nil)
        case .settlement:
            guard let fromId, let toId else { return nil }
            return .settlement(from: fromId, to: toId)
        case .contribution: return assetId.map { .contribution(assetId: $0) }
        case .skip: return .skip(reason: trimmed(reason))
        }
    }

    private func expense(amountMinor: Int64) -> ExpenseInput {
        let isForeign = row.currency != currency
        let lines = parts.map { part in
            let amount = Money.parse(part.amount, currency) ?? 0
            return ExpenseLineInput(
                categoryId: part.categoryId, amountMinor: amountMinor < 0 ? -amount : amount, notes: trimmed(part.notes),
                paidByUserId: part.ownerId
            )
        }
        return ExpenseInput(
            date: row.date, amountMinor: amountMinor, merchant: trimmed(merchant), categoryId: lines.isEmpty ? categoryId : nil,
            accountId: row.accountId, paidByUserId: ownerId, notes: trimmed(notes), version: nil, tripId: nil,
            originalAmountMinor: isForeign ? KotlinLong(longLong: -row.amountMinor) : nil, originalCurrency: isForeign ? row.currency : nil,
            split: nil, createsDebt: true, lines: lines, refundOfId: amountMinor < 0 ? refundOfId : nil, bankRows: [row.ref]
        )
    }

    private func income(movedMinor: Int64) -> IncomeInput {
        let isDeduction = kind == .deduction
        let tax = withheldTax
        return IncomeInput(
            date: row.date, amountMinor: isDeduction ? -movedMinor : movedMinor + (tax ?? 0), source: trimmed(source),
            accountId: row.accountId, recipientUserId: recipientId, notes: trimmed(incomeNotes), version: nil,
            earnedMonth: isDeduction ? row.suggestion?.earnedMonth : nil, kind: isDeduction ? .deduction : .earning, deductedFromId: nil,
            deductions: tax.map { [PayslipDeduction(source: "Tax on interest", amountMinor: $0, notes: "")] } ?? [],
            bankRows: [row.ref], categoryId: isDeduction ? nil : incomeCategoryId
        )
    }

    private func trimmed(_ text: String) -> String { text.trimmingCharacters(in: .whitespacesAndNewlines) }
}

extension BankRow {
    var ref: BankRowRef { BankRowRef(id: id, version: version) }

    /** What the bank calls it. */
    var title: String {
        [text, counterpartyName, counterpartyAccount].first { !$0.isEmpty } ?? (hint.isEmpty ? "Bank row" : hint)
    }
}
