import Shared
import SwiftUI

/** Bank rows waiting to be filed: what each will become, with one tap to confirm it and a sheet to change it first. */
struct InboxView: View {
    let model: InboxModel
    @Environment(Reminders.self) private var reminders
    @State private var reviewing: InboxItem?
    /** The item whose reasons to skip are offered. */
    @State private var skipping: InboxItem?
    /** The item to type another reason for. */
    @State private var explaining: InboxItem?
    @State private var skipReason = ""

    var body: some View {
        NavigationStack {
            content
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .background(Theme.background)
                .navigationTitle("Inbox")
                .toolbar {
                    ToolbarItem(placement: .topBarTrailing) {
                        NavigationLink { DecidedView(inbox: model) } label: {
                            Label("Recently decided", systemImage: "clock.arrow.circlepath")
                        }
                    }
                }
        }
        .safeAreaInset(edge: .bottom) {
            if let filed = model.lastFiled {
                UndoBar(text: filed.label) { Task { await model.undo() } }
                    .transition(.move(edge: .bottom).combined(with: .opacity))
            }
        }
        .animation(.default, value: model.lastFiled)
        .sheet(item: $reviewing) { InboxReviewView(draft: $0.draft, inbox: model) }
        .alert(
            "Skip \(explaining?.draft.row.title ?? "")?", isPresented: Binding { explaining != nil } set: { if !$0 { explaining = nil } },
            presenting: explaining
        ) { item in
            TextField("Why", text: $skipReason)
            Button("Cancel", role: .cancel) {}
            Button("Skip") { Task { await model.skip(item.draft, reason: skipReason) } }
                .disabled(skipReason.trimmingCharacters(in: .whitespaces).isEmpty)
        } message: { item in
            Text(whySkip(item))
        }
        .task { await model.load() }
    }

    private func whySkip(_ item: InboxItem) -> String {
        "Why isn't it spending or income?" + (item.draft.pair == nil ? "" : " Skips both rows.")
    }

    @ViewBuilder private var content: some View {
        switch model.state {
        case .loading:
            ProgressView()
        case .failed(let message):
            LoadFailedView(message: message, retry: model.load)
        case .ready(let content):
            let items = model.items
            let transfers = items.filter(\.isExactTransfer)
            List {
                if let problem = model.problem {
                    Text(problem).font(AppFont.small).foregroundStyle(Theme.destructive).listRowBackground(Theme.background)
                }
                ForEach(content.bankProblems) { problem in
                    Label(problem.message, systemImage: "exclamationmark.triangle")
                        .font(AppFont.small)
                        .foregroundStyle(Theme.destructive)
                        .listRowBackground(Theme.background)
                        .listRowSeparator(.hidden)
                }
                section("Transfers", transfers, content) {
                    if transfers.count > 1 {
                        Button("Confirm all \(transfers.count)") { Task { await model.confirmTransfers() } }
                            .font(AppFont.label)
                            .foregroundStyle(Theme.foreground)
                    }
                }
                section("Ready", items.filter { $0.status == .ready && !$0.isExactTransfer }, content)
                section("Needs a look", items.filter { if case .look = $0.status { true } else { false } }, content)
                section("Waiting for the other side", items.filter { $0.status == .waiting }, content)
            }
            .listStyle(.plain)
            .animation(.default, value: items.map(\.id))
            .overlay {
                if items.isEmpty {
                    ContentUnavailableView {
                        Label("All done", systemImage: "checkmark.circle")
                    } description: {
                        Text("New bank rows show up here.")
                    } actions: {
                        // After a no, only the Account tab offers it again, with the way to change it.
                        if !reminders.isOn, !reminders.isBlocked {
                            Button("Remind me when new ones come") {
                                Task { await reminders.turnOn(session: model.session, openIds: model.openIds) }
                            }
                        }
                    }
                }
            }
            .refreshable { await model.load() }
        }
    }

    @ViewBuilder private func section(
        _ title: String, _ items: [InboxItem], _ content: InboxModel.Content, @ViewBuilder action: () -> some View = { EmptyView() }
    ) -> some View {
        if !items.isEmpty {
            Section {
                ForEach(items) { item in
                    InboxRow(
                        item: item, content: content, currency: model.household.currency,
                        review: { reviewing = item }, confirm: { Task { await model.file(item.draft) } }
                    )
                    .listRowBackground(Theme.background)
                    .swipeActions(edge: .leading) {
                        if item.status == .ready {
                            Button("Confirm", systemImage: "checkmark") { Task { await model.file(item.draft) } }.tint(Theme.income)
                        } else {
                            Button("Review", systemImage: "pencil") { reviewing = item }.tint(Theme.hues[5])
                        }
                    }
                    .swipeActions(edge: .trailing) {
                        // Confirming one that's to be skipped does it already.
                        if item.draft.kind != .skip || item.status != .ready {
                            Button("Skip", systemImage: "forward.end") { skipping = item }.tint(Theme.muted)
                        }
                    }
                    .confirmationDialog(
                        "Skip \(item.draft.row.title)?", isPresented: Binding { skipping?.id == item.id } set: { if !$0 { skipping = nil } },
                        titleVisibility: .visible
                    ) {
                        ForEach(item.draft.skipReasons, id: \.self) { reason in
                            Button(reason) { Task { await model.skip(item.draft, reason: reason) } }
                        }
                        Button("Other…") {
                            skipReason = ""
                            explaining = item
                        }
                    } message: {
                        Text(whySkip(item))
                    }
                }
            } header: {
                HStack {
                    Text(title).font(AppFont.label).foregroundStyle(Theme.muted)
                    Spacer()
                    action()
                }
            }
        }
    }
}

private struct InboxRow: View {
    let item: InboxItem
    let content: InboxModel.Content
    let currency: String
    let review: () -> Void
    let confirm: () -> Void

    private var draft: FilingDraft { item.draft }

    var body: some View {
        HStack(spacing: 12) {
            Button(action: review) {
                VStack(alignment: .leading, spacing: 4) {
                    HStack(alignment: .firstTextBaseline, spacing: 12) {
                        Text(title).lineLimit(2)
                        Spacer(minLength: 0)
                        Text(amount)
                            .font(AppFont.amount)
                            .foregroundStyle(draft.kind != .transfer && draft.row.amountMinor > 0 ? Theme.income : Theme.foreground)
                            .layoutPriority(1)
                    }
                    detail.font(AppFont.small).foregroundStyle(Theme.muted)
                    if case .look(let reason) = item.status { Text(reason).font(AppFont.label) }
                }
                .contentShape(.rect)
            }
            .buttonStyle(.plain)
            .accessibilityElement(children: .combine)
            .accessibilityHint("Opens it to change")
            if item.status == .ready {
                Button(action: confirm) {
                    Image(systemName: "checkmark")
                        .font(.system(size: 15, weight: .semibold))
                        .foregroundStyle(Theme.foreground)
                        .frame(width: 44, height: 44)
                        .background(Theme.surface, in: .circle)
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Confirm \(title)")
                // VoiceOver takes a checkmark for something already picked.
                .accessibilityRemoveTraits(.isSelected)
            }
        }
        .padding(.vertical, 2)
    }

    /** What it will become. */
    private var title: String {
        switch draft.kind {
        case .expense: draft.merchant.isEmpty ? draft.row.title : draft.merchant
        case .income, .deduction: draft.source.isEmpty ? draft.row.title : draft.source
        case .transfer: route
        case .settlement: "\(content.memberName(draft.fromId)) → \(content.memberName(draft.toId))"
        case .contribution: content.assets.first { $0.id == draft.assetId }?.name ?? "Investment"
        case .skip: draft.row.title
        }
    }

    private var route: String {
        let own = content.accountName(draft.row.accountId)
        let other = switch draft.otherSide {
        case .row: content.accountName(draft.pair?.accountId)
        case .account(let id): content.accountName(id)
        case nil: draft.row.title
        }
        return draft.row.amountMinor < 0 ? "\(own) → \(other)" : "\(other) → \(own)"
    }

    /** Money moved between accounts has no sign of its own. */
    private var amount: String {
        let minor = draft.kind == .transfer ? abs(draft.row.amountMinor) : draft.row.amountMinor
        return (draft.kind != .transfer && minor > 0 ? "+" : "") + Money.format(minor, draft.row.currency)
    }

    @ViewBuilder private var detail: some View {
        let day = Day(draft.row.date).title()
        switch draft.kind {
        case .expense where draft.parts.isEmpty:
            HStack(spacing: 6) {
                CategoryDot(categoryId: draft.categoryId, categories: content.categories)
                Text(shortCategory(draft.categoryId)).lineLimit(1)
                Avatar(userId: draft.ownerId, members: content.members)
                Text(day).layoutPriority(1)
            }
            if draft.row.amountMinor > 0 { Text("Refund") }
        case .expense:
            HStack(spacing: 6) {
                Image(systemName: "square.split.2x1").imageScale(.small).accessibilityHidden(true)
                Text("Split in \(draft.parts.count) · \(day)")
            }
        case .income:
            HStack(spacing: 6) {
                CategoryDot(categoryId: draft.incomeCategoryId, categories: content.categories)
                Text(shortCategory(draft.incomeCategoryId)).lineLimit(1)
                Avatar(userId: draft.recipientId, members: content.members)
                Text(day).layoutPriority(1)
            }
        case .deduction:
            Text("Taken off income · \(day)")
        case .transfer:
            Text(draft.pair == nil ? "Transfer · \(day)" : day)
        case .settlement:
            Text("Settling up · \(day)")
        case .contribution:
            Text("Invested · \(day)")
        case .skip:
            Text(draft.reason.isEmpty ? "Skip · \(day)" : "Skip: \(draft.reason) · \(day)")
        }
    }

    private func shortCategory(_ id: String?) -> String { content.categories.first { $0.id == id }?.name ?? "Uncategorized" }
}
