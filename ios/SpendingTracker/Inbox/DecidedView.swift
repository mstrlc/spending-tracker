import Shared
import SwiftUI

/** The last days' decisions, each with a button that puts it back in the Inbox. */
struct DecidedView: View {
    @State private var model: DecidedModel
    @State private var asking: DecidedItem?

    init(inbox: InboxModel) {
        _model = State(initialValue: DecidedModel(inbox: inbox))
    }

    var body: some View {
        content
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background(Theme.background)
            .navigationTitle("Recently decided")
            .navigationBarTitleDisplayMode(.inline)
            .task { await model.load() }
            // The undo bar still shows here, and what it puts back leaves this list.
            .onChange(of: model.inbox.content) { Task { await model.load() } }
    }

    @ViewBuilder private var content: some View {
        switch model.state {
        case .loading:
            ProgressView()
        case .failed(let message):
            LoadFailedView(message: message) { await model.load() }
        case .ready(let items):
            List {
                if let problem = model.problem {
                    Text(problem).font(AppFont.small).foregroundStyle(Theme.destructive).listRowBackground(Theme.background)
                }
                Section {
                    ForEach(items) { item in
                        row(item).listRowBackground(Theme.background)
                    }
                } footer: {
                    if !items.isEmpty {
                        Text("The last \(DecidedModel.days) days. Older ones are on the web.")
                            .font(AppFont.small)
                            .foregroundStyle(Theme.muted)
                    }
                }
            }
            .listStyle(.plain)
            .animation(.default, value: items.map(\.id))
            .overlay {
                if items.isEmpty {
                    ContentUnavailableView(
                        "Nothing decided lately", systemImage: "clock.arrow.circlepath",
                        description: Text("What you confirm or skip shows up here for \(DecidedModel.days) days.")
                    )
                }
            }
            .refreshable { await model.load() }
        }
    }

    private func row(_ item: DecidedItem) -> some View {
        HStack(spacing: 12) {
            VStack(alignment: .leading, spacing: 4) {
                HStack(alignment: .firstTextBaseline, spacing: 12) {
                    Text(item.title).lineLimit(2)
                    Spacer(minLength: 0)
                    Text(Money.format(item.row.outcome == .transfer ? abs(item.row.amountMinor) : item.row.amountMinor, item.row.currency))
                        .font(AppFont.amount)
                        .layoutPriority(1)
                }
                Text(outcome(item)).font(AppFont.small).foregroundStyle(Theme.muted)
                Text(decision(item)).font(AppFont.small).foregroundStyle(Theme.muted)
            }
            .accessibilityElement(children: .combine)
            Button {
                // Nothing is lost by putting a skipped one back.
                if item.hasRecord { asking = item } else { Task { await model.putBack(item) } }
            } label: {
                Image(systemName: "arrow.uturn.backward")
                    .font(.system(size: 15, weight: .semibold))
                    .foregroundStyle(Theme.foreground)
                    .frame(width: 44, height: 44)
                    .background(Theme.surface, in: .circle)
            }
            .buttonStyle(.plain)
            .disabled(model.isPuttingBack)
            .accessibilityLabel("Put \(item.title) back")
            .confirmationDialog(
                "Put \(item.title) back in the Inbox?", isPresented: Binding { asking?.id == item.id } set: { if !$0 { asking = nil } },
                titleVisibility: .visible
            ) {
                Button("Put back", role: .destructive) { Task { await model.putBack(item) } }
            } message: {
                Text("The \(record(item)) made from it is deleted, with any changes since. One entered by hand stays.")
            }
        }
        .padding(.vertical, 2)
    }

    private func outcome(_ item: DecidedItem) -> String {
        let day = Day(item.row.date).title()
        guard item.hasRecord else { return "Skipped: \(item.row.skipReason ?? "") · \(day)" }
        return "\(record(item).capitalized) · \(day)"
    }

    private func decision(_ item: DecidedItem) -> String {
        let who = item.row.decidedAuto
            ? "Filed automatically"
            : model.inbox.content?.members.first { $0.userId == item.row.decidedByUserId }.map { "By \($0.displayName)" } ?? "Decided"
        guard let day = item.decidedOn else { return who }
        return "\(who), \(day == .today ? "today" : day.title())"
    }

    private func record(_ item: DecidedItem) -> String {
        switch item.row.outcome {
        case .income: "income"
        case .transfer: "transfer"
        case .settlement: "settlement"
        case .contribution: "investment"
        case .expense, .pending, .skipped: "expense"
        }
    }
}
