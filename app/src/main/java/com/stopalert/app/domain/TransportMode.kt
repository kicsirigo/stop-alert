package com.stopalert.app.domain

enum class TransportMode(
    val displayName: String,
    val shortLabel: String,
    val defaultRadiusMeters: Int,
    val minRecommendedMeters: Int,
    val maxRecommendedMeters: Int,
    val speedLeadSeconds: Float,
    val tip: String
) {
    CAR(
        displayName = "Car / Highway",
        shortLabel = "Car",
        defaultRadiusMeters = 2500,
        minRecommendedMeters = 1500,
        maxRecommendedMeters = 5000,
        speedLeadSeconds = 20f,
        tip = "Alert early for highway exits and lane changes."
    ),
    TRAIN(
        displayName = "Train / Rail",
        shortLabel = "Train",
        defaultRadiusMeters = 2000,
        minRecommendedMeters = 1000,
        maxRecommendedMeters = 3000,
        speedLeadSeconds = 20f,
        tip = "Prevents overshooting fast commuter rail stops."
    ),
    BUS(
        displayName = "Bus",
        shortLabel = "Bus",
        defaultRadiusMeters = 1000,
        minRecommendedMeters = 500,
        maxRecommendedMeters = 2000,
        speedLeadSeconds = 12f,
        tip = "Balanced for city traffic and frequent stops."
    ),
    TRAM_METRO(
        displayName = "Tram / Metro",
        shortLabel = "Tram",
        defaultRadiusMeters = 500,
        minRecommendedMeters = 300,
        maxRecommendedMeters = 800,
        speedLeadSeconds = 8f,
        tip = "Tighter urban stops; relies on network/GPS on surface segments."
    ),
    BIKE_WALK(
        displayName = "Bike / Walk",
        shortLabel = "Walk",
        defaultRadiusMeters = 250,
        minRecommendedMeters = 150,
        maxRecommendedMeters = 400,
        speedLeadSeconds = 5f,
        tip = "Small radius for low-speed travel."
    );

    companion object {
        fun fromNameOrDefault(name: String?): TransportMode {
            return entries.firstOrNull { it.name == name } ?: BUS
        }
    }
}
