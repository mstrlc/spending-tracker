import Observation
import Shared

/** Lists the user's households; a single one is opened right away. */
@Observable
final class HouseholdsModel {
    enum State: Equatable {
        case loading
        case ready([Household])
        case failed(String)
    }

    private(set) var state = State.loading
    @ObservationIgnored private let session: SessionStore

    init(session: SessionStore) {
        self.session = session
    }

    func load() async {
        state = .loading
        do {
            let households = try await session.backend.households()
            if households.count == 1 {
                session.open(households[0], hasOthers: false)
            } else {
                state = .ready(households)
            }
        } catch {
            if let message = session.message(for: error, fallback: "Could not load your households.") { state = .failed(message) }
        }
    }

    func pick(_ household: Household) {
        session.open(household, hasOthers: true)
    }
}
