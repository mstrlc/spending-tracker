import Foundation
import Shared
import Testing
@testable import SpendingTracker

@MainActor
struct OverviewModelTests {
    private let november = Month(year: 2026, number: 11)

    @Test func loadsTheMonthWithItsCategories() async {
        let backend = FakeBackend()
        backend.categoriesResult = .success([.fake("food")])
        let model = OverviewModel(session: makeSession(backend), household: .fake(), months: MonthPager(november))
        await model.load()
        #expect(model.state == .ready(.fake(month: november), [.fake("food")]))
        #expect(!model.isStale)
    }

    @Test func aLateAnswerForAnOlderMonthIsDropped() async {
        let backend = FakeBackend()
        let model = OverviewModel(session: makeSession(backend), household: .fake(), months: MonthPager(november))
        // The user pages on, and the next month loads, while November's answer is still under way.
        backend.onOverview = { month in
            if month == self.november {
                model.months.month = month.shifted(by: 1)
                await model.load()
            }
            return .fake(month: month)
        }
        await model.load()
        #expect(model.state == .ready(.fake(month: november.shifted(by: 1)), []))
    }

    @Test func aFailedRefreshKeepsTheFigures() async {
        let backend = FakeBackend()
        let model = OverviewModel(session: makeSession(backend), household: .fake(), months: MonthPager(november))
        await model.load()
        backend.onOverview = { _ in throw offline }
        await model.load()
        #expect(model.state == .ready(.fake(month: november), []))
        #expect(model.refreshError != nil)
    }

    @Test func aMonthThatFailsToLoadDoesNotShowAnotherMonthsFigures() async {
        let backend = FakeBackend()
        let model = OverviewModel(session: makeSession(backend), household: .fake(), months: MonthPager(november))
        await model.load()
        backend.onOverview = { _ in throw ApiFailure(status: 500, code: "internal", message: "Something broke") }
        model.months.month = november.shifted(by: -1)
        #expect(model.isStale)
        await model.load()
        #expect(model.state == .failed("Something broke"))
    }

    @Test func anEndedSessionGoesBackToLogin() async {
        let backend = FakeBackend()
        backend.onOverview = { _ in throw unauthorized }
        let session = makeSession(backend)
        session.open(.fake(), hasOthers: false)
        await OverviewModel(session: session, household: .fake()).load()
        #expect(session.phase == .loggedOut)
        #expect(session.notice != nil)
    }

    @Test func comparesSpendingWithTheSameDayOfATypicalMonth() {
        #expect(Overview.fake(spending: 30_000, typicalSpending: 60_000, daysElapsed: 15).spendingPacePercent == 100)
        #expect(Overview.fake(spending: 30_000, typicalSpending: 60_000).spendingPacePercent == 50)
        #expect(Overview.fake(typicalSpending: 60_000, daysElapsed: 0).spendingPacePercent == nil)
        #expect(Overview.fake().spendingPacePercent == nil)
    }
}

@MainActor
struct CategoryTests {
    private let categories: [Shared.Category] = [
        .fake("salary", kind: .income), .fake("food"), .fake("groceries", parent: "food"), .fake("travel"),
    ]

    @Test func huesFollowTheTopLevelOrderWithIncomeCountedApart() {
        #expect(Hues.index(of: "salary", in: categories) == 0)
        #expect(Hues.index(of: "food", in: categories) == 0)
        #expect(Hues.index(of: "groceries", in: categories) == 0)
        #expect(Hues.index(of: "travel", in: categories) == 1)
        #expect(Hues.index(of: nil, in: categories) == nil)
        let many = (0..<9).map { Shared.Category.fake("c\($0)") }
        #expect(Hues.index(of: "c8", in: many) == 0)
    }

    @Test func namesIncludeTheParent() {
        #expect(categories.name(of: "groceries") == "Food › Groceries")
        #expect(categories.name(of: "food") == "Food")
        #expect(categories.name(of: nil) == "Uncategorized")
    }
}
