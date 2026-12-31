import AuthenticationServices
import SwiftUI

struct LoginView: View {
    private enum Field { case server, email, password }

    @State private var model: LoginModel
    @FocusState private var focus: Field?
    @Environment(\.webAuthenticationSession) private var webSession

    init(session: SessionStore) {
        _model = State(initialValue: LoginModel(session: session))
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                VStack(alignment: .leading, spacing: 4) {
                    Text("Spending Tracker").font(AppFont.headline).accessibilityAddTraits(.isHeader)
                    Text("Self-hosted household ledger").foregroundStyle(Theme.muted)
                }
                .padding(.bottom, 8)

                field("Server URL") {
                    TextField("", text: $model.serverUrl)
                        .keyboardType(.URL)
                        .textContentType(.URL)
                        .focused($focus, equals: .server)
                        .submitLabel(model.usesPassword ? .next : .go)
                        .onSubmit { if model.usesPassword { focus = .email } else { submit() } }
                        .accessibilityLabel("Server URL")
                }
                if model.usesPassword {
                    field("Email") {
                        TextField("", text: $model.email)
                            .keyboardType(.emailAddress)
                            .textContentType(.username)
                            .focused($focus, equals: .email)
                            .submitLabel(.next)
                            .onSubmit { focus = .password }
                            .accessibilityLabel("Email")
                    }
                    field("Password") {
                        SecureField("", text: $model.password)
                            .textContentType(.password)
                            .focused($focus, equals: .password)
                            .submitLabel(.go)
                            .onSubmit(submit)
                            .accessibilityLabel("Password")
                    }
                }

                if let error = model.error {
                    Text(error).font(AppFont.small).foregroundStyle(Theme.destructive)
                }

                Button(action: submit) {
                    Text(model.isLoading ? "Logging in…" : "Log in")
                        .font(AppFont.title)
                        .foregroundStyle(Theme.onPrimary)
                        .frame(maxWidth: .infinity, minHeight: 48)
                        .background(Theme.primary.opacity(model.canSubmit ? 1 : 0.5), in: .rect(cornerRadius: 12))
                }
                .buttonStyle(.plain)
                .disabled(!model.canSubmit)

                VStack(alignment: .leading, spacing: 4) {
                    if !model.usesPassword {
                        Text("Opens your server's login page, where your password manager can fill in your login.")
                            .font(AppFont.small)
                            .foregroundStyle(Theme.muted)
                    }
                    Button(model.usesPassword ? "Log in on the server's page instead" : "Use email and password here instead") {
                        focus = nil
                        model.usesPassword.toggle()
                    }
                    .font(AppFont.small)
                    .frame(minHeight: 44)
                    .disabled(model.isLoading)
                }
            }
            .textInputAutocapitalization(.never)
            .autocorrectionDisabled()
            .frame(maxWidth: 420)
            .padding(24)
            .padding(.top, 64)
            .frame(maxWidth: .infinity)
        }
        .scrollDismissesKeyboard(.interactively)
    }

    private func submit() {
        focus = nil
        Task {
            await model.submit { page in
                // Ephemeral: the page's own login doesn't stay behind in Safari, so logging out of the app is enough.
                try await webSession.authenticate(using: page, callbackURLScheme: WebLogin.callbackScheme, preferredBrowserSession: .ephemeral)
            }
        }
    }

    private func field(_ label: String, @ViewBuilder input: () -> some View) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(label).font(AppFont.label).foregroundStyle(Theme.muted).accessibilityHidden(true)
            input()
                .padding(.horizontal, 12)
                .frame(minHeight: 48)
                .background(Theme.surface, in: .rect(cornerRadius: 12))
        }
    }
}
