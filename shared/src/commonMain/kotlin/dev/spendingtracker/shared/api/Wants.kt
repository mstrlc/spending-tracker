package dev.spendingtracker.shared.api

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class WantStatus {
    @SerialName("wanted") WANTED,
    @SerialName("bought") BOUGHT,
    /** Nobody wants it any more. */
    @SerialName("dropped") DROPPED,
}

/** Whether something can be bought from money no goal claims, now or in any later month of the forecast. */
@Serializable
enum class WantFit {
    @SerialName("now") NOW,
    /** Not yet, but by the end of a month within the year. */
    @SerialName("later") LATER,
    @SerialName("not_within_year") NOT_WITHIN_YEAR,
}

/** Something a member, or the household, would like to buy. */
@Serializable
data class Want(
    val id: String,
    val name: String,
    /** The product's page; empty for none. */
    val url: String,
    val imageUrl: String,
    val shop: String,
    /** In the household currency; null while unknown. */
    val priceMinor: Long?,
    val categoryId: String?,
    /** Who it's for; null for joint. */
    val ownerUserId: String?,
    val notes: String,
    val status: WantStatus,
    val version: Int,
    /** As if it were the only thing bought; null unless it's wanted, has a price and money at hand is known. */
    val fit: WantFit?,
    /** The month (YYYY-MM) by whose end it fits, when that's [WantFit.LATER]. */
    val fitMonth: String?,
)

/** Body for creating and updating a want; [version] is required when updating. */
@Serializable
data class WantInput(
    val name: String,
    val url: String = "",
    val imageUrl: String = "",
    val shop: String = "",
    val priceMinor: Long? = null,
    val categoryId: String? = null,
    val ownerUserId: String? = null,
    val notes: String = "",
    val status: WantStatus = WantStatus.WANTED,
    val version: Int? = null,
)

@Serializable
data class WantsOverview(
    /** Wanted ones first, then bought, then dropped; the newest first in each. */
    val wants: List<Want>,
    /**
     * The most that can be spent today without leaving the goals short now or in any month of the coming year; 0 when
     * they already are. Null while no balance is known.
     */
    val freeMinor: Long?,
    /** The month (YYYY-MM) that holds [freeMinor] down, when less is free then than today. */
    val lowestMonth: String?,
    /** What the wanted ones with a price cost together, and when all of them fit. */
    val totalMinor: Long,
    val totalFit: WantFit?,
    val totalFitMonth: String?,
    /** Without goals all money at hand counts as free. */
    val hasGoals: Boolean,
    /** Without planned income the forecast only falls. */
    val hasPlannedIncome: Boolean,
)

@Serializable
data class WantPreviewInput(val url: String)

/** What a product's page says about it, to fill in a want with; empty or null where it says nothing. */
@Serializable
data class WantPreview(
    val url: String,
    val name: String,
    val imageUrl: String,
    val shop: String,
    /** In the household currency, converted when the shop sells in another one. */
    val priceMinor: Long?,
    val originalPriceMinor: Long?,
    val originalCurrency: String?,
)
