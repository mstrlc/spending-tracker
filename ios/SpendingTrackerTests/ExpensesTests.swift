import Foundation
import Shared
import Testing
@testable import SpendingTracker

private let november = Month(year: 2026, number: 11)

@MainActor
private func makeList(_ backend: FakeBackend, undoTime: Duration = .seconds(60)) async -> ExpensesModel {
    let session = makeSession(backend)
    session.open(.fake(), hasOthers: false)
    let model = ExpensesModel(session: session, household: .fake(), months: MonthPager(november), undoTime: undoTime)
    await model.load()
    return model
}

@MainActor
struct ExpensesModelTests {
    private func ids(_ model: ExpensesModel) -> [String] { model.days.flatMap(\.expenses).map(\.id) }

    @Test func groupsByDayNewestFirst() async {
        let backend = FakeBackend()
        let late = Day(year: 2026, month: 11, day: 20)
        backend.onExpenses = { _ in [.fake(id: "a", day: late), .fake(id: "b", day: late), .fake(id: "c")] }
        let model = await makeList(backend)
        #expect(model.days.map(\.day) == [late, Day(year: 2026, month: 11, day: 5)])
        #expect(ids(model) == ["a", "b", "c"])
    }

    @Test func searchIgnoresCaseAndDiacriticsAndLooksInsideSplits() async {
        let backend = FakeBackend()
        backend.categoriesResult = .success([.fake("food"), .fake("travel")])
        backend.onExpenses = { _ in [
            .fake(id: "merchant", merchant: "Kavárna Žabka"), .fake(id: "note", notes: "ranní KÁVA"),
            .fake(id: "split", lines: [
                ExpenseLine(categoryId: "food", amountMinor: 1, notes: "", paidByUserId: nil),
                ExpenseLine(categoryId: "travel", amountMinor: 1, notes: "", paidByUserId: nil),
            ]),
        ] }
        let model = await makeList(backend)
        model.search = " kava "
        #expect(ids(model) == ["merchant", "note"])
        model.search = "Travel"
        #expect(ids(model) == ["split"])
        model.search = ""
        #expect(ids(model).count == 3)
    }

    @Test func aLateAnswerForAnOlderMonthIsDropped() async {
        let backend = FakeBackend()
        let model = await makeList(backend)
        backend.onExpenses = { month in
            if month == november {
                model.months.month = month.shifted(by: 1)
                await model.load()
            }
            return []
        }
        await model.load()
        #expect(model.content?.month == november.shifted(by: 1))
    }

    @Test func deletingWaitsForUndo() async {
        let backend = FakeBackend()
        backend.onExpenses = { _ in [.fake()] }
        let model = await makeList(backend)
        model.delete(.fake())
        #expect(ids(model).isEmpty)
        #expect(backend.deleted.isEmpty)
        // A refresh meanwhile still gets the row from the server.
        await model.load()
        #expect(ids(model).isEmpty)

        model.undoDelete()
        #expect(ids(model) == ["e1"])
        await model.commitDelete()
        #expect(backend.deleted.isEmpty)
    }

    @Test func theDeleteGoesOutWhenTheTimeIsOver() async throws {
        let backend = FakeBackend()
        backend.onExpenses = { _ in [.fake()] }
        let model = await makeList(backend, undoTime: .milliseconds(10))
        model.delete(.fake())
        for _ in 0..<200 where backend.deleted.isEmpty { try await Task.sleep(for: .milliseconds(10)) }
        #expect(backend.deleted.map(\.id) == ["e1"])
        #expect(backend.deleted.first?.version == 3)
        #expect(model.pendingDelete == nil)
        #expect(ids(model).isEmpty)
    }

    @Test func deletingAnotherSettlesTheFirst() async throws {
        let backend = FakeBackend()
        backend.onExpenses = { _ in [.fake(id: "a"), .fake(id: "b")] }
        let model = await makeList(backend)
        model.delete(.fake(id: "a"))
        model.delete(.fake(id: "b"))
        for _ in 0..<200 where backend.deleted.isEmpty { try await Task.sleep(for: .milliseconds(10)) }
        #expect(backend.deleted.map(\.id) == ["a"])
        #expect(model.pendingDelete?.id == "b")
        model.undoDelete()
        #expect(ids(model) == ["b"])
    }

    @Test func aFailedDeleteBringsTheRowBack() async {
        let backend = FakeBackend()
        backend.onExpenses = { _ in [.fake()] }
        let model = await makeList(backend)
        backend.deleteResult = .failure(ApiFailure(status: 409, code: "version_conflict"))
        model.delete(.fake())
        await model.commitDelete()
        #expect(ids(model) == ["e1"])
        #expect(model.problem?.contains("changed on another device") == true)

        backend.deleteResult = .failure(ApiFailure(status: 404, code: "not_found"))
        model.delete(.fake())
        await model.commitDelete()
        #expect(ids(model).isEmpty)
        #expect(model.problem == nil)
    }

    @Test func deletingARefundReloadsWhatItRefunded() async {
        let backend = FakeBackend()
        backend.onExpenses = { _ in [.fake(id: "refund", refundOf: "e0"), .fake(id: "e0", version: 1)] }
        let model = await makeList(backend)
        backend.onExpenses = { _ in [.fake(id: "e0", version: 2)] }
        model.delete(.fake(id: "refund", refundOf: "e0"))
        await model.commitDelete()
        #expect(model.content?.expenses.map(\.version) == [2])
    }

    @Test func aSavedExpenseTakesItsPlaceOrLeavesTheMonth() async {
        let backend = FakeBackend()
        backend.onExpenses = { _ in [.fake(id: "b")] }
        let model = await makeList(backend)
        model.upsert(.fake(id: "a"))
        model.upsert(.fake(id: "c", day: Day(year: 2026, month: 11, day: 9)))
        #expect(ids(model) == ["c", "a", "b"])
        model.upsert(.fake(id: "a", day: Day(year: 2026, month: 12, day: 1)))
        #expect(ids(model) == ["c", "b"])
    }
}

@MainActor
struct ExpenseEditorModelTests {
    private func editor(
        _ expense: Expense? = nil, _ backend: FakeBackend = FakeBackend(), today: Day = Day(year: 2026, month: 11, day: 20)
    ) async throws -> (ExpenseEditorModel, ExpensesModel) {
        backend.onExpenses = { _ in expense.map { [$0] } ?? [] }
        let list = await makeList(backend)
        return (ExpenseEditorModel(expense: expense, content: try #require(list.content), list: list, today: today), list)
    }

    @Test func aNewExpenseIsPositiveAndDatedToday() async throws {
        let backend = FakeBackend()
        let (editor, list) = try await editor(nil, backend)
        #expect(!editor.canSave)
        editor.fields.amount = "129,90"
        editor.fields.merchant = " Alza "
        #expect(await editor.save())
        let input = try #require(backend.created.first)
        #expect(input.amountMinor == 12_990)
        #expect(input.merchant == "Alza")
        #expect(Day(input.date) == Day(year: 2026, month: 11, day: 20))
        #expect(input.version == nil)
        #expect(list.days.count == 1)
    }

    @Test func inAnotherMonthANewExpenseStartsOnItsFirstDay() async throws {
        let (editor, _) = try await editor(today: Day(year: 2027, month: 1, day: 4))
        #expect(editor.fields.day == november.firstDay)
    }

    @Test(arguments: ["45", "-45"])
    func aRefundIsNegative(amount: String) async throws {
        let backend = FakeBackend()
        let (editor, _) = try await editor(nil, backend)
        editor.fields.amount = amount
        editor.fields.isRefund = true
        #expect(await editor.save())
        #expect(backend.created.first?.amountMinor == -4_500)
    }

    @Test func editingKeepsWhatTheFormDoesNotShow() async throws {
        let backend = FakeBackend()
        let expense = Expense.fake(trip: "t1", original: (520, "EUR"), createsDebt: false)
        let (editor, _) = try await editor(expense, backend)
        #expect(editor.isAmountLocked)
        editor.fields.notes = "Dinner"
        #expect(await editor.save())
        let input = try #require(backend.updated.first?.input)
        #expect(input.amountMinor == expense.amountMinor)
        #expect(input.notes == "Dinner")
        #expect(input.version?.int32Value == 3)
        #expect(input.tripId == "t1")
        #expect(input.originalAmountMinor?.int64Value == 520)
        #expect(input.originalCurrency == "EUR")
        #expect(!input.createsDebt)
    }

    @Test func aLinkedRefundKeepsItsSignAndLinkUntilItStopsBeingOne() async throws {
        let backend = FakeBackend()
        let (editor, _) = try await editor(.fake(amount: -4_550, refundOf: "e0"), backend)
        #expect(editor.fields.isRefund)
        editor.fields.notes = "Returned"
        #expect(await editor.save())
        #expect(backend.updated.last?.input.amountMinor == -4_550)
        #expect(backend.updated.last?.input.refundOfId == "e0")

        editor.fields.isRefund = false
        #expect(editor.losesRefundLink)
        #expect(await editor.save())
        #expect(backend.updated.last?.input.amountMinor == 4_550)
        #expect(backend.updated.last?.input.refundOfId == nil)
    }

    @Test func splitExpensesCannotBeSaved() async throws {
        let line = ExpenseLine(categoryId: nil, amountMinor: 1, notes: "", paidByUserId: nil)
        for expense in [Expense.fake(lines: [line, line]), .fake(split: [Share(userId: "u1", weight: 1)])] {
            let backend = FakeBackend()
            let (editor, _) = try await editor(expense, backend)
            #expect(editor.isReadOnly)
            editor.fields.notes = "x"
            #expect(await editor.save() == false)
            #expect(backend.updated.isEmpty)
        }
    }

    @Test func anInvalidAmountIsNotSent() async throws {
        let backend = FakeBackend()
        let (editor, _) = try await editor(nil, backend)
        for text in ["abc", "0", "1,234"] {
            editor.fields.amount = text
            #expect(await editor.save() == false)
            #expect(editor.error != nil)
        }
        #expect(backend.created.isEmpty)
    }

    @Test func aConflictShowsTheLatestVersion() async throws {
        let backend = FakeBackend()
        let (editor, list) = try await editor(.fake(), backend)
        backend.saveResult = .failure(ApiFailure(status: 409, code: "version_conflict"))
        backend.onExpenses = { _ in [.fake(amount: 20_000, version: 4)] }
        editor.fields.notes = "Mine"
        #expect(await editor.save() == false)
        #expect(editor.error?.contains("another device") == true)
        #expect(Money.parse(editor.fields.amount, "CZK") == 20_000)
        #expect(!editor.hasChanges)
        #expect(list.days.first?.expenses.first?.version == 4)

        backend.saveResult = .success(.fake(version: 5))
        editor.fields.notes = "Mine"
        #expect(await editor.save())
        #expect(backend.updated.last?.input.version?.int32Value == 4)
    }

    @Test func whoseFollowsTheAccountUntilPicked() async throws {
        let backend = FakeBackend()
        backend.accountsResult = .success([.fake("hers", owner: "alice"), .fake("joint")])
        let (editor, _) = try await editor(nil, backend)
        editor.pickAccount("hers")
        #expect(editor.fields.ownerId == "alice")
        editor.pickOwner("bob")
        editor.pickAccount("joint")
        #expect(editor.fields.ownerId == "bob")
    }

    @Test func offersArchivedChoicesOnlyWhereTheyAreInUse() async throws {
        let backend = FakeBackend()
        backend.categoriesResult = .success([.fake("food"), .fake("old", archived: true), .fake("salary", kind: .income)])
        backend.accountsResult = .success([.fake("main"), .fake("closed", status: .closed)])
        let (new, _) = try await editor(nil, backend)
        #expect(new.categories.map(\.id) == ["food"])
        #expect(new.accounts.map(\.id) == ["main"])
        let (existing, _) = try await editor(.fake(category: "old", account: "closed"), backend)
        #expect(existing.categories.map(\.id) == ["food", "old"])
        #expect(existing.accounts.map(\.id) == ["main", "closed"])
    }
}
