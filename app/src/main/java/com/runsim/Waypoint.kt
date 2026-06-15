package com.runsim

import java.io.Serializable

data class Waypoint(
    val latitude: Double,
    val longitude: Double,
    val paceSecPerKm: Int = 300,
    val name: String? = null
) : Serializable
