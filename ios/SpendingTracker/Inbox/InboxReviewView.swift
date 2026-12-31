import Shared
import SwiftUI

/** The sheet for changing what an Inbox item becomes before confirming it. */
struct InboxReviewView: View {
    @State private var draft: FilingDraft
    @State private var isSaving = false
    private let original: FilingDraft
    private let inbox: InboxModel
    private let content: InboxModel.Content
    @Environment(\.dismiss) private var dismiss

    init(draft: FilingDraft, inbox: InboxModel) {
        _draft = State(initialValue: draft)
        original = draft
        self.inbox = inbox
        content = draft.content
    }

    var body: some View {
        NavigationStack {
            Form {
                if let problem = inbox.problem {
                    Text(problem).font(AppFont.small).foregroundStyle(Theme.destructive)
                }
                bankSection
                duplicates
                Section {
                    Picker("File as", selection: $draft.kind) {
                        ForEach(kinds, id: \.self) { Text(name(of: $0)).tag($0) }
                    }
                } footer: {
                    if !isSplit { hint }
                }
                fields
            }
            .disabled(isSaving)
            .scrollDismissesKeyboard(.interactively)
            .navigationTitle("Review")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    let canConfirm = draft.problem == nil && !isSaving
                    Button(isSaving ? "Saving…" : "Confirm") { run { await inbox.file(draft) } }
                        .disabled(!canConfirm)
                        // The app's tint hides the system's dimming.
                        .foregroundStyle(canConfirm ? Theme.foreground : Theme.muted.opacity(0.5))
                }
            }
        }
        // The sheet starts from the system's font and tint again.
        .font(AppFont.body)
        .tint(Theme.primary)
        .interactiveDismissDisabled(draft != original || isSaving)
    }

    /** Closes the sheet once `action` worked. */
    private func run(_ action: @escaping () async -> Bool) {
        isSaving = true
        Task {
            if await action() { dismiss() }
            isSaving = false
        }
    }

    // MARK: What the bank says

    private var bankSection: some View {
        Section("From the bank") {
            bankRow(draft.row)
            if let pair = draft.pair, original.pair != nil {
                bankRow(pair)
                Button("These don't belong together") { draft.unpair() }
            }
        }
    }

    private func bankRow(_ row: BankRow) -> some View {
        LabeledContent {
            Text((row.amountMinor > 0 ? "+" : "") + Money.format(row.amountMinor, row.currency)).font(AppFont.amount)
        } label: {
            Text(row.title)
            VStack(alignment: .leading, spacing: 2) {
                Text("\(Day(row.date).title()) · \(content.accountName(row.accountId))")
                if !row.message.isEmpty, row.message != row.title { Text(row.message) }
                if !row.hint.isEmpty, row.hint != row.title { Text(row.hint) }
            }
            .font(AppFont.small)
            .foregroundStyle(Theme.muted)
        }
    }

    @ViewBuilder private var duplicates: some View {
        let found = draft.row.suggestion?.duplicates ?? []
        if !found.isEmpty {
            Section {
                ForEach(found, id: \.id) { duplicate in
                    Button { run { await inbox.link(draft, to: duplicate) } } label: {
                        LabeledContent {
                            Text(Money.format(duplicate.amountMinor, inbox.household.currency)).font(AppFont.amount)
                        } label: {
                            Text(duplicate.label.isEmpty ? "Without a name" : duplicate.label)
                            Text(Day(duplicate.date).title())
                        }
                    }
                }
            } header: {
                Text("Already entered?")
            } footer: {
                Text("Tap the one this is, and it won't count twice.").font(AppFont.small).foregroundStyle(Theme.muted)
            }
        }
    }

    // MARK: What it becomes

    private var isSplit: Bool { draft.kind == .expense && !draft.parts.isEmpty }

    /** What's missing, or worth a look. */
    @ViewBuilder private var hint: some View {
        if let text = draft.problem ?? draft.doubt { Text(text).font(AppFont.small).foregroundStyle(Theme.muted) }
    }

    private var kinds: [FilingDraft.Kind] {
        FilingDraft.Kind.allCases.filter { $0 != .contribution || !content.assets.isEmpty }
    }

    private func name(of kind: FilingDraft.Kind) -> String {
        switch kind {
        case .expense: draft.row.amountMinor > 0 ? "Refund" : "Expense"
        case .income: "Income"
        case .deduction: "Taken off income"
        case .transfer: "Transfer"
        case .settlement: "Settling up"
        case .contribution: "Investment"
        case .skip: "Skip"
        }
    }

    @ViewBuilder private var fields: some View {
        switch draft.kind {
        case .expense: expenseFields
        case .income, .deduction: incomeFields
        case .transfer: transferFields
        case .settlement:
            Section {
                MemberPicker(title: "Who paid", noneLabel: "Choose", selection: $draft.fromId, members: content.members)
                MemberPicker(title: "Who got it", noneLabel: "Choose", selection: $draft.toId, members: content.members)
            }
        case .contribution:
            Section {
                Picker("Investment", selection: $draft.assetId) {
                    Text("Choose").tag(String?.none)
                    ForEach(content.assets, id: \.id) { Text($0.name).tag(String?.some($0.id)) }
                }
                .pickerStyle(.navigationLink)
            }
        case .skip:
            Section {
                TextField("Why", text: $draft.reason, prompt: Text("Why it isn't spending or income"))
            } footer: {
                if draft.pair != nil { Text("Skips both rows.").font(AppFont.small).foregroundStyle(Theme.muted) }
            }
        }
    }

    @ViewBuilder private var expenseFields: some View {
        let refundable = draft.row.amountMinor > 0 ? draft.row.suggestion?.refundCandidates ?? [] : []
        Section {
            if !refundable.isEmpty {
                Picker("Refund of", selection: Binding(get: { draft.refundOfId }, set: { draft.pickRefunded($0) })) {
                    Text("None of these").tag(String?.none)
                    ForEach(refundable, id: \.id) { candidate in
                        Text("\(candidate.label) · \(Day(candidate.date).title()) · \(Money.format(candidate.amountMinor, inbox.household.currency))")
                            .tag(String?.some(candidate.id))
                    }
                }
                .pickerStyle(.navigationLink)
            }
            textRow("Merchant", $draft.merchant)
            if draft.parts.isEmpty {
                CategoryPicker(selection: $draft.categoryId, options: spendingCategories(with: draft.categoryId), categories: content.categories)
                MemberPicker(title: "Whose", selection: $draft.ownerId, members: content.members)
            }
        }
        ForEach($draft.parts) { $part in
            Section {
                LabeledContent("Amount (\(inbox.household.currency))") {
                    TextField("Amount", text: $part.amount, prompt: Text(verbatim: "0"))
                        .font(AppFont.amount)
                        .keyboardType(.decimalPad)
                        .multilineTextAlignment(.trailing)
                }
                CategoryPicker(selection: $part.categoryId, options: spendingCategories(with: part.categoryId), categories: content.categories)
                MemberPicker(title: "Whose", selection: $part.ownerId, members: content.members)
                TextField("Notes", text: $part.notes, axis: .vertical)
                Button("Remove part") {
                    if let index = draft.parts.firstIndex(where: { $0.id == part.id }) { draft.removeParts(at: [index]) }
                }
                .foregroundStyle(Theme.destructive)
            }
        }
        Section {
            Button(isSplit ? "Add part" : "Split between categories or people") { draft.addPart() }
                .disabled(draft.movedMinor == nil)
        } footer: {
            // Next to the amounts it's about.
            if isSplit { hint }
        }
        Section { TextField("Notes", text: $draft.notes, axis: .vertical) }
    }

    private var incomeFields: some View {
        Section {
            textRow(draft.kind == .deduction ? "Taken by" : "From", $draft.source)
            if draft.kind == .income {
                CategoryPicker(
                    selection: $draft.incomeCategoryId, options: content.categories.filter { $0.kind == .income && !$0.archived },
                    categories: content.categories
                )
            }
            MemberPicker(title: "Whose", selection: $draft.recipientId, members: content.members)
            if draft.kind == .deduction, let month = draft.row.suggestion?.earnedMonth { LabeledContent("Off income for", value: month) }
            TextField("Notes", text: $draft.incomeNotes, axis: .vertical)
        } footer: {
            if draft.kind == .income, let tax = draft.row.suggestion?.withheldTaxMinor {
                Text("Adds the \(Money.format(tax.int64Value, inbox.household.currency)) of tax the bank kept as a deduction.")
                    .font(AppFont.small)
                    .foregroundStyle(Theme.muted)
            }
        }
    }

    private var transferFields: some View {
        let isOut = draft.row.amountMinor < 0
        let candidates = draft.row.suggestion?.transferCandidates ?? []
        return Section {
            Picker(isOut ? "Moved to" : "Moved from", selection: Binding(get: { draft.otherSide }, set: { draft.pickOtherSide($0) })) {
                Text("Choose").tag(FilingDraft.OtherSide?.none)
                if !candidates.isEmpty {
                    Section("Waiting in the Inbox") {
                        ForEach(candidates, id: \.rowId) { side in
                            Text("\(content.accountName(side.accountId)) · \(Day(side.date).title()) · \(Money.format(side.amountMinor, side.currency))")
                                .tag(FilingDraft.OtherSide?.some(.row(side.rowId)))
                        }
                    }
                }
                Section("Accounts") {
                    ForEach(content.accounts.filter { $0.id != draft.row.accountId }, id: \.id) {
                        Text($0.name).tag(FilingDraft.OtherSide?.some(.account($0.id)))
                    }
                }
            }
            .pickerStyle(.navigationLink)
        } footer: {
            if case .account(let id) = draft.otherSide, content.readAccountIds.contains(id) {
                Text("The bank reports this account too. If its side still comes, you'll have to skip it.")
                    .font(AppFont.small)
                    .foregroundStyle(Theme.muted)
            }
        }
    }

    private func textRow(_ title: String, _ text: Binding<String>) -> some View {
        LabeledContent(title) {
            TextField(title, text: text, prompt: Text(verbatim: "")).multilineTextAlignment(.trailing)
        }
    }

    /** Spending categories in use, plus the one already picked. */
    private func spendingCategories(with id: String?) -> [Shared.Category] {
        content.categories.filter { ($0.kind != .income && !$0.archived) || $0.id == id }
    }
}
