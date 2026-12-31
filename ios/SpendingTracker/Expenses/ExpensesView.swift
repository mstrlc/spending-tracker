import Shared
import SwiftUI

/** The month's expenses by day, with search, adding, and deleting with undo. */
struct ExpensesView: View {
    private enum Editing: Identifiable {
        case new
        case existing(Expense)

        var id: String {
            switch self {
            case .new: "new"
            case .existing(let expense): expense.id
            }
        }
    }

    @Bindable var model: ExpensesModel
    @State private var editing: Editing?

    var body: some View {
        NavigationStack {
            content
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .background(Theme.background)
                .navigationTitle(model.months.month.title())
                .toolbar {
                    MonthButtons(months: model.months)
                    if #available(iOS 26, *) { ToolbarSpacer(.fixed, placement: .topBarTrailing) }
                    ToolbarItem(placement: .topBarTrailing) {
                        Button("Add expense", systemImage: "plus") { editing = .new }
                            .disabled(model.content == nil || model.isStale)
                    }
                }
        }
        .safeAreaInset(edge: .bottom) {
            if let expense = model.pendingDelete {
                UndoBar(text: "Deleted \(expense.title)", undo: model.undoDelete)
                    .transition(.move(edge: .bottom).combined(with: .opacity))
            }
        }
        .animation(.default, value: model.pendingDelete)
        .sheet(item: $editing) { editing in
            if let content = model.content {
                switch editing {
                case .new: ExpenseEditorView(expense: nil, content: content, list: model)
                case .existing(let expense): ExpenseEditorView(expense: expense, content: content, list: model)
                }
            }
        }
        .task(id: model.months.month) { await model.load() }
    }

    @ViewBuilder private var content: some View {
        switch model.state {
        case .loading:
            ProgressView()
        case .failed(let message):
            LoadFailedView(message: message, retry: model.load)
        case .ready(let content):
            let days = model.days
            List {
                if let problem = model.problem {
                    Text(problem).font(AppFont.small).foregroundStyle(Theme.destructive).listRowBackground(Theme.background)
                }
                ForEach(days) { group in
                    Section {
                        ForEach(group.expenses, id: \.id) { expense in
                            Button { editing = .existing(expense) } label: {
                                ExpenseRow(expense: expense, content: content, currency: model.household.currency)
                            }
                            .buttonStyle(.plain)
                            .listRowBackground(Theme.background)
                            .swipeActions {
                                Button("Delete", systemImage: "trash", role: .destructive) { model.delete(expense) }
                                    .tint(Theme.destructive)
                            }
                        }
                    } header: {
                        Text(group.day.title()).font(AppFont.label).foregroundStyle(Theme.muted)
                    }
                }
            }
            .listStyle(.plain)
            .overlay {
                if days.isEmpty {
                    if model.search.isEmpty {
                        ContentUnavailableView("No expenses this month", systemImage: "tray")
                    } else {
                        ContentUnavailableView.search(text: model.search)
                    }
                }
            }
            .opacity(model.isStale ? 0.4 : 1)
            .disabled(model.isStale)
            .searchable(text: $model.search, prompt: "Merchant, note or category")
            .refreshable { await model.load() }
        }
    }
}

private struct ExpenseRow: View {
    let expense: Expense
    let content: ExpensesModel.Content
    let currency: String

    var body: some View {
        HStack(spacing: 12) {
            VStack(alignment: .leading, spacing: 4) {
                Text(expense.title).lineLimit(1)
                HStack(spacing: 6) {
                    if expense.lines.isEmpty {
                        CategoryDot(categoryId: expense.categoryId, categories: content.categories)
                        Text(content.categories.first { $0.id == expense.categoryId }?.name ?? "Uncategorized").lineLimit(1)
                    } else {
                        Image(systemName: "square.split.2x1").imageScale(.small).accessibilityHidden(true)
                        Text("Split")
                    }
                    // A split between people has no one owner to show.
                    if Set(expense.lines.map(\.paidByUserId)).count < 2 {
                        Avatar(userId: expense.paidByUserId, members: content.members)
                    }
                }
                .font(AppFont.small)
                .foregroundStyle(Theme.muted)
            }
            Spacer(minLength: 8)
            VStack(alignment: .trailing, spacing: 4) {
                Text(Money.format(expense.amountMinor, currency))
                    .font(AppFont.amount)
                    .foregroundStyle(expense.isRefund ? Theme.income : Theme.foreground)
                if expense.isRefund {
                    Text("Refund").font(AppFont.small).foregroundStyle(Theme.muted)
                } else if expense.refundedMinor > 0 {
                    Text("Refunded \(Money.formatAmount(expense.refundedMinor, currency))").font(AppFont.small).foregroundStyle(Theme.muted)
                }
            }
            .layoutPriority(1)
        }
        .padding(.vertical, 2)
        .contentShape(.rect)
        .accessibilityElement(children: .combine)
    }
}

private struct UndoBar: View {
    let text: String
    let undo: () -> Void

    var body: some View {
        HStack {
            Text(text).lineLimit(1)
            Spacer()
            Button("Undo", action: undo).font(AppFont.title)
        }
        .foregroundStyle(Theme.onPrimary)
        .padding(.horizontal, 16)
        .frame(minHeight: 48)
        .background(Theme.primary, in: .rect(cornerRadius: 14))
        .padding(.horizontal, 16)
        .padding(.bottom, 8)
        .onAppear { AccessibilityNotification.Announcement("\(text). Undo available.").post() }
    }
}
