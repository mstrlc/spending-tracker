import Shared
import SwiftUI

struct HouseholdsView: View {
    let session: SessionStore
    @State private var model: HouseholdsModel

    init(session: SessionStore) {
        self.session = session
        _model = State(initialValue: HouseholdsModel(session: session))
    }

    var body: some View {
        switch model.state {
        case .loading:
            ProgressView().task { await model.load() }
        case .failed(let message):
            screen { LoadFailedView(message: message, retry: model.load) }
        case .ready(let households) where households.isEmpty:
            screen {
                ContentUnavailableView(
                    "No household yet", systemImage: "house",
                    description: Text("Create one, or accept an invite, in the web app at \(session.serverUrl).")
                )
            }
        case .ready(let households):
            screen {
                List(households, id: \.id) { household in
                    Button { model.pick(household) } label: {
                        HStack {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(household.name)
                                Text(household.currency).font(AppFont.small).foregroundStyle(Theme.muted)
                            }
                            Spacer()
                            Image(systemName: "chevron.right").font(.footnote).foregroundStyle(Theme.muted).accessibilityHidden(true)
                        }
                        .contentShape(.rect)
                    }
                    .buttonStyle(.plain)
                    .listRowBackground(Theme.background)
                }
                .listStyle(.plain)
            }
        }
    }

    private func screen(@ViewBuilder content: () -> some View) -> some View {
        NavigationStack {
            content()
                .navigationTitle("Your households")
                .toolbar { Button("Log out") { Task { await session.logout() } } }
        }
    }
}
