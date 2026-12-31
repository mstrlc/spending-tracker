import Shared
import SwiftUI

/** A dot in the category's hue; a dashed ring when there's none, like the web's. */
struct CategoryDot: View {
    let categoryId: String?
    let categories: [Shared.Category]

    var body: some View {
        Group {
            if let index = Hues.index(of: categoryId, in: categories) {
                Circle().fill(Theme.hues[index])
            } else {
                Circle().strokeBorder(Theme.muted, style: StrokeStyle(lineWidth: 1, dash: [2, 1.5]))
            }
        }
        .frame(width: 8, height: 8)
        .accessibilityHidden(true)
    }
}

/** A failed load in place of a screen's content, with another try. */
struct LoadFailedView: View {
    let message: String
    let retry: () async -> Void

    var body: some View {
        ContentUnavailableView {
            Label("Couldn't load", systemImage: "exclamationmark.triangle")
        } description: {
            Text(message)
        } actions: {
            Button("Try again") { Task { await retry() } }
        }
    }
}

extension [Shared.Category] {
    /** "Parent › Child" for a subcategory, "Uncategorized" for none. */
    func name(of id: String?) -> String {
        guard let category = first(where: { $0.id == id }) else { return "Uncategorized" }
        guard let parent = first(where: { $0.id == category.parentId }) else { return category.name }
        return "\(parent.name) › \(category.name)"
    }
}
