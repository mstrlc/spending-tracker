import Foundation
import Shared
import Testing
@testable import SpendingTracker

private let content = InboxModel.Content(
    rows: [], categories: [.fake("food"), .fake("pay", kind: .income)],
    accounts: [.fake("joint"), .fake("kb", owner: "alice"), .fake("revolut", owner: "alice"), .fake("bobs", owner: "bob")],
    members: [.fake("alice"), .fake("bob")], assets: [], readAccountIds: ["joint", "kb", "revolut"]
)
private let today = Day(year: 2026, month: 11, day: 8)

@MainActor
private func items(_ rows: [BankRow]) -> [InboxItem] {
    var content = content
    content.rows = rows
    return InboxItem.items(of: content, currency: "CZK", today: today)
}

@MainActor
private func item(_ row: BankRow) -> InboxItem { items([row])[0] }

/** The two sides of a top-up, each the other's best candidate. */
@MainActor
private func topUp(_ a: String = "out", _ b: String = "in", received: Int64 = 50_000) -> [BankRow] {
    [
        .fake(a, amount: -50_000, account: "kb", text: "Revolut", suggestion: .fake(.transfer, transferTo: [b])),
        .fake(b, amount: received, account: "revolut", text: "Top-Up", suggestion: .fake(.transfer, transferTo: [a])),
    ]
}

private func expense(_ filing: Filing?) -> ExpenseInput? { if case .expense(let input) = filing { input } else { nil } }
private func income(_ filing: Filing?) -> IncomeInput? { if case .income(let input) = filing { input } else { nil } }

@MainActor
struct FilingDraftTests {
    @Test func moneyOutIsAPositiveExpenseMadeFromTheRow() throws {
        let item = item(.fake(version: 4, suggestion: .fake(owner: "bob")))
        #expect(item.status == .ready)
        let input = try #require(expense(item.draft.filing))
        #expect(input.amountMinor == 12_990)
        #expect(input.merchant == "Lidl")
        #expect(input.categoryId == "food")
        #expect(input.paidByUserId == "bob")
        #expect(input.accountId == "joint")
        #expect(input.bankRows == [BankRowRef(id: "r1", version: 4)])
        #expect(input.originalCurrency == nil)
    }

    @Test func moneyInIsARefundOfTheExpenseItMatches() throws {
        let one = item(.fake(amount: 5_000, suggestion: .fake(amount: -5_000, refunds: [.fake("e9", label: "Alza")])))
        #expect(one.status == .ready)
        let input = try #require(expense(one.draft.filing))
        #expect(input.amountMinor == -5_000)
        #expect(input.refundOfId == "e9")
        #expect(input.merchant == "Alza")

        let several = item(.fake(amount: 5_000, suggestion: .fake(refunds: [.fake("a", label: "A"), .fake("b", label: "B")])))
        #expect(several.status == .look("Which expense does it refund?"))
    }

    @Test func incomeThatMayBeARefundNeedsALook() throws {
        let row = BankRow.fake(
            amount: 5_000, suggestion: .fake(.income, category: "pay", source: "Alza", refunds: [.fake("e9", label: "Alza")])
        )
        var draft = item(row).draft
        #expect(draft.doubt == "Income, or a refund of Alza?")
        draft.kind = .expense
        draft.categoryId = nil
        #expect(draft.doubt == nil)
        #expect(expense(draft.filing)?.refundOfId == "e9")
        draft.pickRefunded(nil)
        #expect(draft.doubt == "Needs a category")
    }

    @Test func aForeignRowKeepsWhatItCostAndNeedsARate() throws {
        let priced = item(.fake(amount: -1_000, currency: "EUR", suggestion: .fake(amount: 24_300)))
        let input = try #require(expense(priced.draft.filing))
        #expect(input.amountMinor == 24_300)
        #expect(input.originalAmountMinor?.int64Value == 1_000)
        #expect(input.originalCurrency == "EUR")

        let unpriced = item(.fake(amount: -1_000, currency: "EUR", suggestion: .fake(amount: nil)))
        #expect(unpriced.status == .look("No exchange rate for that day yet"))
        #expect(unpriced.draft.filing == nil)
    }

    @Test func guessesWithGapsNeedALook() {
        #expect(item(.fake(suggestion: .fake(category: nil))).status == .look("Needs a category"))
        #expect(item(.fake(suggestion: .fake(merchant: ""))).status == .look("Needs a merchant"))
        let duplicate = DuplicateCandidate(record: .expense, id: "e1", date: today.shared, amountMinor: 12_990, label: "Lidl")
        #expect(item(.fake(suggestion: .fake(duplicates: [duplicate]))).status == .look("Looks like Lidl you already entered"))
    }

    @Test func aPreparedSplitWinsOverTheGuess() throws {
        let draft = SplitDraft(
            lines: [
                ExpenseLineInput(categoryId: "food", amountMinor: 10_000, notes: "Magnesium", paidByUserId: "bob"),
                ExpenseLineInput(categoryId: "food", amountMinor: 2_990, notes: "", paidByUserId: nil),
            ],
            merchant: "Alza", notes: "", source: "Alza order 1"
        )
        let item = item(.fake(suggestion: .fake(.transfer), draft: draft))
        #expect(item.status == .ready)
        let input = try #require(expense(item.draft.filing))
        #expect(input.merchant == "Alza")
        #expect(input.notes == "Alza order 1")
        #expect(input.categoryId == nil)
        #expect(input.lines.map(\.amountMinor) == [10_000, 2_990])
        #expect(input.lines.map(\.paidByUserId) == ["bob", nil])
        #expect(input.lines[0].notes == "Magnesium")
    }

    @Test func aPreparedSingleLineIsJustItsCategoryAndNote() throws {
        let line = ExpenseLineInput(categoryId: "food", amountMinor: 12_990, notes: "Almonds", paidByUserId: nil)
        // The web repeats the line's note in the notes; it shouldn't be there twice.
        let draft = SplitDraft(lines: [line], merchant: "Alza", notes: "Almonds", source: "Alza order 2")
        let input = try #require(expense(item(.fake(draft: draft)).draft.filing))
        #expect(input.lines.isEmpty)
        #expect(input.categoryId == "food")
        #expect(input.notes == "Alza order 2 · Almonds")
    }

    @Test func splittingHasToAddUp() {
        var draft = item(.fake()).draft
        draft.addPart()
        #expect(draft.parts.count == 2)
        #expect(draft.problem == "Every part needs an amount")
        draft.parts[0].amount = "100"
        #expect(draft.unsplitMinor == 2_990)
        draft.parts[1].amount = "20"
        #expect(draft.unsplitMinor == 990)
        #expect(draft.filing == nil)
        draft.parts[1].amount = "30"
        #expect(draft.unsplitMinor == -10)
        draft.parts[1].amount = "29,90"
        #expect(draft.problem == nil)
        #expect(expense(draft.filing)?.lines.map(\.amountMinor) == [10_000, 2_990])

        draft.parts[1].categoryId = "pay"
        draft.removeParts(at: [0])
        #expect(draft.parts.isEmpty)
        #expect(draft.categoryId == "pay")
        #expect(expense(draft.filing)?.amountMinor == 12_990)
    }

    @Test func interestIsRecordedBeforeItsTax() throws {
        let row = BankRow.fake(amount: 5_020, account: "kb", suggestion: .fake(.income, category: "pay", source: "Interest", tax: 886))
        let input = try #require(income(item(row).draft.filing))
        #expect(input.amountMinor == 5_906)
        #expect(input.deductions.map(\.amountMinor) == [886])
        #expect(input.recipientUserId == "alice")
        #expect(input.kind == .earning)
    }

    @Test func aDeductionIsPositiveAndForItsMonth() throws {
        let suggestion = BankRowSuggestion.fake(
            .income, category: nil, owner: "bob", source: "OSSZ", incomeKind: .deduction, earnedMonth: "2026-10", notes: "advance"
        )
        let item = item(.fake(amount: -338_500, suggestion: suggestion))
        #expect(item.status == .ready)
        let input = try #require(income(item.draft.filing))
        #expect(input.amountMinor == 338_500)
        #expect(input.kind == .deduction)
        #expect(input.earnedMonth == "2026-10")
        #expect(input.recipientUserId == "bob")
        #expect(input.notes == "advance")
        #expect(input.categoryId == nil)
    }

    @Test func aRowThatMovedNothingIsSkipped() {
        let item = item(.fake(amount: 0))
        #expect(item.status == .ready)
        #expect(item.draft.filing == .skip(reason: "No money moved"))
    }

    @Test func aRulesSkipKeepsItsReason() {
        #expect(item(.fake(suggestion: .fake(skip: "Netflix"))).draft.filing == .skip(reason: "Netflix"))
    }

    @Test func settlingUpNeedsBothPeople() {
        let known = item(.fake(amount: -100, account: "kb", suggestion: .fake(.settlement, settle: ("alice", "bob"))))
        #expect(known.status == .ready)
        #expect(known.draft.filing == .settlement(from: "alice", to: "bob"))
        #expect(item(.fake(amount: -100, account: "kb", suggestion: .fake(.settlement))).status == .look("Who paid whom?"))
    }
}

@MainActor
struct InboxItemTests {
    @Test func theTwoSidesOfATransferAreOneItem() {
        let found = items(topUp())
        #expect(found.count == 1)
        #expect(found[0].isExactTransfer)
        #expect(found[0].draft.rows.map(\.id) == ["out", "in"])
        #expect(found[0].draft.filing == .transfer(otherAccountId: nil))
    }

    @Test func sidesThatDifferNeedALook() {
        let found = items(topUp(received: 49_000))
        #expect(found.map(\.status) == [.look("The two sides differ")])
        #expect(!found[0].isExactTransfer)
    }

    @Test func onlyRowsThatChooseEachOtherArePaired() {
        var rows = topUp()
        rows.append(.fake("late", amount: -50_000, account: "kb", suggestion: .fake(.transfer, transferTo: ["in"])))
        let found = items(rows)
        #expect(found.map(\.id) == ["out", "late"])
        #expect(found[1].draft.pair == nil)
        #expect(found[1].status == .look("Which account is the other side?"))
    }

    @Test func aMissingSideIsWaitedForAWeek() {
        func alone(_ day: Int, to account: String) -> InboxItem {
            item(.fake(day: Day(year: 2026, month: 11, day: day), amount: -100, suggestion: .fake(.transfer, transferAccount: account)))
        }
        #expect(alone(1, to: "revolut").status == .waiting)
        #expect(items([.fake(day: Day(year: 2026, month: 10, day: 31), amount: -100, suggestion: .fake(.transfer, transferAccount: "revolut"))])[0]
            .status == .look("The other side hasn't come"))
        // Nothing ever comes from an account no bank reports.
        #expect(alone(1, to: "bobs").status == .ready)
        #expect(alone(1, to: "bobs").draft.filing == .transfer(otherAccountId: "bobs"))
    }

    @Test func unpairingLeavesTheOtherRowAlone() {
        var draft = items(topUp())[0].draft
        draft.unpair()
        #expect(draft.rows.map(\.id) == ["out"])
        draft.kind = .transfer
        #expect(draft.filing == nil)
    }
}

@MainActor
struct InboxModelTests {
    private func makeInbox(_ backend: FakeBackend, _ rows: [BankRow], undoTime: Duration = .seconds(60)) async -> InboxModel {
        backend.categoriesResult = .success(content.categories)
        backend.accountsResult = .success(content.accounts)
        backend.membersResult = .success(content.members)
        backend.feedAccountIds = ["joint", "kb", "revolut"]
        backend.onInbox = { rows.filter { row in !backend.filed.contains { $0.rows.contains(row.id) } } }
        let session = makeSession(backend)
        session.open(.fake(), hasOthers: false)
        let model = InboxModel(session: session, household: .fake(), undoTime: undoTime)
        await model.load()
        return model
    }

    @Test func confirmingFilesTheRowAndOffersUndo() async {
        let backend = FakeBackend()
        let model = await makeInbox(backend, [.fake("a", version: 4), .fake("b")])
        #expect(model.openCount == 2)
        #expect(await model.file(model.items[0].draft))
        #expect(backend.filed.map(\.rows) == [["a"]])
        #expect(model.items.map(\.id) == ["b"])
        #expect(model.lastFiled?.label == "Added Lidl")

        backend.onInbox = { [.fake("a", version: 6), .fake("b")] }
        await model.undo()
        // Filing raised the row's version.
        #expect(backend.unfiled == [[BankRowRef(id: "a", version: 5)]])
        #expect(model.items.map(\.id) == ["a", "b"])
        #expect(model.lastFiled == nil)
    }

    @Test func aRowBeingFiledIsOffTheListAndCantBeFiledTwice() async {
        let backend = FakeBackend()
        let model = await makeInbox(backend, [.fake("a"), .fake("b")])
        let draft = model.items[0].draft
        backend.onFile = { _ in
            #expect(model.items.map(\.id) == ["b"])
            #expect(await !model.file(draft))
        }
        #expect(await model.file(draft))
        #expect(backend.filed.count == 1)
    }

    @Test func allExactTransfersGoAtOnceAndComeBackTogether() async {
        let backend = FakeBackend()
        let model = await makeInbox(backend, topUp("o1", "i1") + topUp("o2", "i2") + topUp("o3", "i3", received: 1) + [.fake("x")])
        #expect(model.exactTransfers.count == 2)
        await model.confirmTransfers()
        #expect(backend.filed.map(\.rows) == [["o1", "i1"], ["o2", "i2"]])
        #expect(model.items.map(\.id) == ["o3", "x"])
        #expect(model.lastFiled?.label == "Added 2 transfers")
        await model.undo()
        #expect(backend.unfiled.first?.map(\.id) == ["o1", "i1", "o2", "i2"])
    }

    @Test func whatWasFiledBeforeAFailureCanStillBeUndone() async {
        let backend = FakeBackend()
        let model = await makeInbox(backend, topUp("o1", "i1") + topUp("o2", "i2"))
        backend.onInbox = { topUp("o2", "i2") }
        backend.onFile = { if $0[0].id == "o2" { throw offline } }
        await model.confirmTransfers()
        #expect(model.lastFiled?.rows.map(\.id) == ["o1", "i1"])
        #expect(model.items.map(\.id) == ["o2"])
        #expect(model.problem != nil)
    }

    @Test func skippingATransferSkipsBothRowsForTheReasonGiven() async {
        let backend = FakeBackend()
        let model = await makeInbox(backend, topUp("o1", "i1"))
        #expect(await !model.skip(model.items[0].draft, reason: " "))
        #expect(backend.filed.isEmpty)
        #expect(await model.skip(model.items[0].draft, reason: "Test payment "))
        #expect(backend.filed.map(\.rows) == [["o1", "i1"]])
        #expect(backend.filed.map(\.filing) == [.skip(reason: "Test payment")])
        #expect(model.items.isEmpty)
    }

    @Test func aRowDecidedElsewhereJustGoesAway() async throws {
        let backend = FakeBackend()
        let model = await makeInbox(backend, [.fake("a"), .fake("b")])
        backend.onInbox = { [.fake("b")] }
        backend.onFile = { _ in throw ApiFailure(status: 409, code: "already_decided") }
        // Nothing to try again, so the review sheet closes.
        #expect(await model.file(model.items[0].draft))
        #expect(model.items.map(\.id) == ["b"])
        #expect(model.lastFiled == nil)
        #expect(model.problem == nil)
    }

    @Test func aRowChangedElsewhereComesBackAsItIsNow() async throws {
        let backend = FakeBackend()
        let model = await makeInbox(backend, [.fake("a"), .fake("b")])
        backend.onInbox = { [.fake("a"), .fake("b")] }
        backend.onFile = { _ in throw ApiFailure(status: 409, code: "version_conflict") }
        await model.file(model.items[0].draft)
        for _ in 0..<200 where model.items.count < 2 { try await Task.sleep(for: .milliseconds(10)) }
        #expect(model.items.map(\.id) == ["a", "b"])
        #expect(model.problem == nil)
    }

    @Test func confirmingAllGoesOnPastATransferDecidedElsewhere() async {
        let backend = FakeBackend()
        let model = await makeInbox(backend, topUp("o1", "i1") + topUp("o2", "i2"))
        backend.onInbox = { [] }
        backend.onFile = { if $0[0].id == "o1" { throw ApiFailure(status: 409, code: "already_decided") } }
        await model.confirmTransfers()
        #expect(model.lastFiled?.rows.map(\.id) == ["o2", "i2"])
        #expect(model.items.isEmpty)
        #expect(model.problem == nil)
    }

    @Test func anUndoThatComesTooLateSaysSo() async {
        let backend = FakeBackend()
        let model = await makeInbox(backend, [.fake("a")])
        backend.onInbox = { [] }
        await model.file(model.items[0].draft)
        backend.undoFilingResult = .failure(ApiFailure(status: 409, code: "version_conflict"))
        await model.undo()
        #expect(model.problem?.contains("another device") == true)
    }

    @Test func anAnswerFromBeforeFilingIsDropped() async {
        let backend = FakeBackend()
        let model = await makeInbox(backend, [.fake("a"), .fake("b")])
        let draft = model.items[0].draft
        backend.onInbox = {
            backend.onInbox = { [.fake("b")] }
            await model.file(draft)
            return [.fake("a"), .fake("b")]
        }
        await model.load()
        #expect(model.items.map(\.id) == ["b"])
    }

    @Test func linkingFilesUnderTheExistingExpense() async {
        let backend = FakeBackend()
        let duplicate = DuplicateCandidate(record: .expense, id: "e7", date: today.shared, amountMinor: 12_990, label: "Lidl")
        let model = await makeInbox(backend, [.fake("a", suggestion: .fake(duplicates: [duplicate]))])
        #expect(await model.link(model.items[0].draft, to: duplicate))
        #expect(backend.filed.first?.filing == .existingExpense(id: "e7"))
    }

    @Test func undoIsOfferedForAWhile() async throws {
        let backend = FakeBackend()
        let model = await makeInbox(backend, [.fake("a")], undoTime: .milliseconds(10))
        await model.file(model.items[0].draft)
        for _ in 0..<200 where model.lastFiled != nil { try await Task.sleep(for: .milliseconds(10)) }
        #expect(model.lastFiled == nil)
        await model.undo()
        #expect(backend.unfiled.isEmpty)
    }

    @Test func anEndedSessionGoesBackToLogin() async {
        let backend = FakeBackend()
        let model = await makeInbox(backend, [.fake("a")])
        backend.onFile = { _ in throw unauthorized }
        #expect(await !model.file(model.items[0].draft))
        #expect(model.session.phase == .loggedOut)
    }
}
