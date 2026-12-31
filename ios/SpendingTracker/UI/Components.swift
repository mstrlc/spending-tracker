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

/** A member's initials in a circle of their hue; a neutral group icon for joint. */
struct Avatar: View {
    let userId: String?
    let members: [Member]

    var body: some View {
        let member = members.first { $0.userId == userId }
        let hue = Hues.index(of: userId, in: members).map { Theme.hues[$0] }
        Group {
            if let member {
                Text(member.displayName.split(separator: " ").prefix(2).compactMap(\.first).map(String.init).joined().uppercased())
            } else {
                Image(systemName: "person.2.fill")
            }
        }
        .font(.system(size: 8, weight: .semibold))
        .foregroundStyle(hue.map { $0.mix(with: Theme.foreground, by: 0.6) } ?? Theme.muted)
        .frame(width: 20, height: 20)
        .background(hue?.opacity(0.22) ?? Theme.surface, in: .circle)
        .accessibilityElement()
        .accessibilityLabel(member?.displayName ?? "Joint")
    }
}

/** Previous and next month, for a screen's toolbar. */
struct MonthButtons: ToolbarContent {
    let months: MonthPager

    var body: some ToolbarContent {
        ToolbarItemGroup(placement: .topBarTrailing) {
            Button("Previous month", systemImage: "chevron.left") { months.month = months.month.shifted(by: -1) }
            Button("Next month", systemImage: "chevron.right") { months.month = months.month.shifted(by: 1) }
        }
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
