import Shared
import SwiftUI

/** The app's main shell: tabs for one household. */
struct MainView: View {
    let session: SessionStore
    let household: Household

    var body: some View {
        TabView {
            Tab("Overview", systemImage: "house") {
                OverviewView(session: session, household: household)
            }
            Tab("Account", systemImage: "person") {
                AccountView(session: session, household: household)
            }
        }
    }
}
