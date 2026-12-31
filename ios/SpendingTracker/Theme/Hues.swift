import Shared
import SwiftUI

/**
 * The same hue assignment as the web's `chips.tsx` and Android's `Hues.kt`: top-level categories take the eight hues in
 * list order, income categories counted apart, so a category looks the same everywhere.
 */
enum Hues {
    /** Index into `Theme.hues` for a category, from its top-level category; nil for none. */
    static func index(of categoryId: String?, in categories: [Shared.Category]) -> Int? {
        guard let category = categories.first(where: { $0.id == categoryId }) else { return nil }
        let rootId = category.parentId ?? category.id
        let isIncome = categories.first { $0.id == rootId }?.kind == .income
        let topLevel = categories.filter { $0.parentId == nil && ($0.kind == .income) == isIncome }
        return topLevel.firstIndex { $0.id == rootId }.map { $0 % Theme.hues.count }
    }

    /** Index into `Theme.hues` for a member, in the members' list order; nil for joint. */
    static func index(of userId: String?, in members: [Member]) -> Int? {
        members.firstIndex { $0.userId == userId }.map { $0 % Theme.hues.count }
    }
}
