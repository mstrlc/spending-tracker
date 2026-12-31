import Shared
import SwiftUI

/** The sheet for adding or editing an expense. */
struct ExpenseEditorView: View {
    @State private var model: ExpenseEditorModel
    @State private var confirmsDelete = false
    @FocusState private var isAmountFocused: Bool
    @Environment(\.dismiss) private var dismiss

    init(expense: Expense?, content: ExpensesModel.Content, list: ExpensesModel) {
        _model = State(initialValue: ExpenseEditorModel(expense: expense, content: content, list: list))
    }

    var body: some View {
        NavigationStack {
            Form {
                if let error = model.error {
                    Text(error).font(AppFont.small).foregroundStyle(Theme.destructive)
                }
                if model.isReadOnly, let expense = model.expense {
                    details(expense)
                } else {
                    form
                }
                if !model.isNew {
                    Button("Delete expense", role: .destructive) { confirmsDelete = true }
                        .foregroundStyle(Theme.destructive)
                        .confirmationDialog("Delete this expense?", isPresented: $confirmsDelete, titleVisibility: .visible) {
                            Button("Delete", role: .destructive) {
                                model.delete()
                                dismiss()
                            }
                        } message: {
                            Text("You can undo for a few seconds after it's deleted.")
                        }
                }
            }
            .disabled(model.isSaving)
            .scrollDismissesKeyboard(.interactively)
            .navigationTitle(model.isNew ? "New expense" : model.isReadOnly ? "Expense" : "Edit expense")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(model.isReadOnly ? "Close" : "Cancel") { dismiss() }
                }
                if !model.isReadOnly {
                    ToolbarItem(placement: .confirmationAction) {
                        Button(model.isSaving ? "Saving…" : "Save") { Task { if await model.save() { dismiss() } } }
                            .disabled(!model.canSave)
                            // The app's tint hides the system's dimming.
                            .foregroundStyle(model.canSave ? Theme.foreground : Theme.muted.opacity(0.5))
                    }
                }
            }
        }
        // The sheet starts from the system's font and tint again.
        .font(AppFont.body)
        .tint(Theme.primary)
        .interactiveDismissDisabled(model.hasChanges || model.isSaving)
        .onAppear { isAmountFocused = model.isNew }
    }

    @ViewBuilder private var form: some View {
        Section {
            LabeledContent("Amount (\(model.household.currency))") {
                TextField("Amount", text: $model.fields.amount, prompt: Text(verbatim: "0"))
                    .font(AppFont.amount)
                    .keyboardType(.decimalPad)
                    .multilineTextAlignment(.trailing)
                    .focused($isAmountFocused)
                    .disabled(model.isAmountLocked)
                    .foregroundStyle(model.isAmountLocked ? Theme.muted : Theme.foreground)
            }
            Toggle("Refund", isOn: $model.fields.isRefund).disabled(model.isAmountLocked).tint(Theme.income)
            DatePicker("Date", selection: date, displayedComponents: .date)
        } footer: {
            Group {
                if let original = originalAmount {
                    Text("Paid as \(original). Change the amount on the web.")
                } else if model.losesRefundLink {
                    Text("As an expense, it will no longer be linked to the one it refunds.")
                }
            }
            .font(AppFont.small)
            .foregroundStyle(Theme.muted)
        }
        Section {
            LabeledContent("Merchant") {
                TextField("Merchant", text: $model.fields.merchant, prompt: Text(verbatim: "")).multilineTextAlignment(.trailing)
            }
            Picker("Category", selection: $model.fields.categoryId) {
                Text("Uncategorized").tag(String?.none)
                ForEach(model.categories, id: \.id) { Text(model.categoryName($0.id)).tag(String?.some($0.id)) }
            }
            .pickerStyle(.navigationLink)
            Picker("Account", selection: Binding(get: { model.fields.accountId }, set: model.pickAccount)) {
                Text("No account").tag(String?.none)
                ForEach(model.accounts, id: \.id) { Text($0.name).tag(String?.some($0.id)) }
            }
            .pickerStyle(.navigationLink)
            Picker("Whose", selection: Binding(get: { model.fields.ownerId }, set: model.pickOwner)) {
                Text("Joint").tag(String?.none)
                ForEach(model.members, id: \.userId) { Text($0.displayName).tag(String?.some($0.userId)) }
            }
        }
        Section {
            TextField("Notes", text: $model.fields.notes, axis: .vertical)
        }
    }

    @ViewBuilder private func details(_ expense: Expense) -> some View {
        let currency = model.household.currency
        Section {
            LabeledContent(expense.isRefund ? "Refund" : "Amount") { Text(Money.format(expense.amountMinor, currency)).font(AppFont.amount) }
            LabeledContent("Date", value: Day(expense.date).title())
            if !expense.merchant.isEmpty { LabeledContent("Merchant", value: expense.merchant) }
            if expense.lines.isEmpty { LabeledContent("Category", value: model.categoryName(expense.categoryId)) }
            if !expense.notes.isEmpty { LabeledContent("Notes", value: expense.notes) }
        } footer: {
            Text("This expense is split. Edit it on the web.").font(AppFont.small).foregroundStyle(Theme.muted)
        }
        if !expense.lines.isEmpty {
            Section("Parts") {
                ForEach(Array(expense.lines.enumerated()), id: \.offset) { _, line in
                    LabeledContent {
                        Text(Money.formatAmount(line.amountMinor, currency)).font(AppFont.amount)
                    } label: {
                        Text(model.categoryName(line.categoryId))
                        Text(model.members.first { $0.userId == line.paidByUserId }?.displayName ?? "Joint")
                    }
                }
            }
        }
    }

    private var date: Binding<Date> {
        Binding(get: { model.fields.day.date() }, set: { model.fields.day = Day(containing: $0) })
    }

    private var originalAmount: String? {
        guard let expense = model.expense, let amount = expense.originalAmountMinor, let currency = expense.originalCurrency else { return nil }
        return Money.format(amount.int64Value, currency)
    }
}
