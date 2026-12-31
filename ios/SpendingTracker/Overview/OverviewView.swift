import Shared
import SwiftUI

/** The month's figures, top categories and merchants. Read-only. */
struct OverviewView: View {
    @State private var model: OverviewModel

    init(session: SessionStore, household: Household) {
        _model = State(initialValue: OverviewModel(session: session, household: household))
    }

    var body: some View {
        NavigationStack {
            content
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .background(Theme.background)
                .navigationTitle(model.month.title())
                .toolbar {
                    ToolbarItemGroup(placement: .topBarTrailing) {
                        Button("Previous month", systemImage: "chevron.left") { model.month = model.month.shifted(by: -1) }
                        Button("Next month", systemImage: "chevron.right") { model.month = model.month.shifted(by: 1) }
                    }
                }
        }
        // A new month cancels the load in flight.
        .task(id: model.month) { await model.load() }
    }

    @ViewBuilder private var content: some View {
        switch model.state {
        case .loading:
            ProgressView()
        case .failed(let message):
            LoadFailedView(message: message, retry: model.load)
        case .ready(let overview, let categories):
            ScrollView {
                VStack(alignment: .leading, spacing: 24) {
                    if let error = model.refreshError {
                        Text(error).font(AppFont.small).foregroundStyle(Theme.destructive)
                    }
                    SummaryFigures(overview: overview, currency: model.household.currency)
                    if !overview.topCategories.isEmpty {
                        TotalsSection(title: "Top categories") {
                            ForEach(Array(overview.topCategories.enumerated()), id: \.offset) { _, total in
                                TotalRow(amount: Money.formatAmount(total.amountMinor, model.household.currency)) {
                                    CategoryDot(categoryId: total.categoryId, categories: categories)
                                    Text(categories.name(of: total.categoryId))
                                }
                            }
                        }
                    }
                    if !overview.topMerchants.isEmpty {
                        TotalsSection(title: "Top merchants") {
                            ForEach(Array(overview.topMerchants.enumerated()), id: \.offset) { _, total in
                                TotalRow(amount: Money.formatAmount(total.amountMinor, model.household.currency)) {
                                    Text(total.name.isEmpty ? "No merchant" : total.name)
                                }
                            }
                        }
                    }
                }
                .padding(16)
                .opacity(model.isStale ? 0.4 : 1)
                .animation(.default, value: model.isStale)
            }
            .refreshable { await model.load() }
        }
    }
}

/** Spending, income, saved and invested as a 2×2 grid of cards. */
private struct SummaryFigures: View {
    let overview: Overview
    let currency: String

    var body: some View {
        Grid(horizontalSpacing: 8, verticalSpacing: 8) {
            GridRow {
                FigureCard(
                    label: "Spending", amountMinor: overview.thisMonth.spendingMinor, currency: currency,
                    note: overview.spendingPacePercent.map { "\($0)% of a typical month" }, isLarge: true
                )
                FigureCard(label: "Income", amountMinor: overview.thisMonth.incomeMinor, currency: currency)
            }
            GridRow {
                FigureCard(label: "Saved", amountMinor: overview.savedMinor, currency: currency)
                FigureCard(label: "Invested", amountMinor: overview.thisMonth.investedMinor, currency: currency)
            }
        }
        .fixedSize(horizontal: false, vertical: true)
    }
}

private struct FigureCard: View {
    let label: String
    let amountMinor: Int64
    let currency: String
    var note: String?
    var isLarge = false

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(label).font(AppFont.label).foregroundStyle(Theme.muted)
            Text(Money.format(amountMinor, currency))
                .font(isLarge ? AppFont.amountLarge : AppFont.amount)
                .lineLimit(1)
                .minimumScaleFactor(0.6)
            if let note {
                Text(note).font(AppFont.small).foregroundStyle(Theme.muted)
            }
        }
        .padding(14)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .background(Theme.surface, in: .rect(cornerRadius: 16))
        .accessibilityElement(children: .combine)
    }
}

private struct TotalsSection<Rows: View>: View {
    let title: String
    @ViewBuilder let rows: Rows

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            Text(title).font(AppFont.title).padding(.bottom, 8).accessibilityAddTraits(.isHeader)
            Rectangle().fill(Theme.border).frame(height: 1).padding(.bottom, 4)
            rows
        }
    }
}

private struct TotalRow<Name: View>: View {
    let amount: String
    @ViewBuilder let name: Name

    var body: some View {
        HStack(spacing: 8) {
            name.lineLimit(1)
            Spacer(minLength: 12)
            Text(amount).font(AppFont.amount).layoutPriority(1)
        }
        .padding(.vertical, 8)
        .accessibilityElement(children: .combine)
    }
}
