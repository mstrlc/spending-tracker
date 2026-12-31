import SwiftUI

struct LoginView: View {
    private enum Field { case server, email, password }

    @State private var model: LoginModel
    @FocusState private var focus: Field?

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
                        .submitLabel(.next)
                        .onSubmit { focus = .email }
                        .accessibilityLabel("Server URL")
                }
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
        Task { await model.submit() }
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
