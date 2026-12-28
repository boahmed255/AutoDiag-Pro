package com.autodiag.pro.cockpit

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlin.math.roundToInt
import kotlin.random.Random

data class TelemetrySample(
    val rpm: Int, val speed: Int, val coolantC: Int, val voltage: Double,
    val throttle: Int, val fuelTrim: Double, val latencyMs: Int
)

class MockObdStream {
    fun samples(risk: Boolean): Flow<TelemetrySample> = flow {
        var tick = 0
        while (true) {
            tick++
            val wave = kotlin.math.sin(tick / 5.0)
            emit(
                TelemetrySample(
                    rpm = (850 + 1050 * (wave + 1) + Random.nextInt(-80, 80)).roundToInt(),
                    speed = (maxOf(0.0, 42 * wave) + Random.nextInt(0, 8)).roundToInt(),
                    coolantC = if (risk) 108 + Random.nextInt(-2, 4) else 87 + Random.nextInt(-2, 3),
                    voltage = if (risk) 11.7 + Random.nextDouble(-0.2, 0.2) else 14.1 + Random.nextDouble(-0.15, 0.15),
                    throttle = (18 + 20 * (wave + 1)).roundToInt(),
                    fuelTrim = if (risk) 18.0 + Random.nextDouble(-2.0, 2.0) else 2.0 + Random.nextDouble(-2.0, 2.0),
                    latencyMs = Random.nextInt(35, 95)
                )
            )
            delay(500)
        }
    }
}