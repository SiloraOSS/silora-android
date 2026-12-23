package org.siloserver.silo.common.livetv

// Smart has its own saved value so a change to its deadline never changes a fixed delay.
enum class LivePlaybackBuffer(val seconds: Int, val savedValue: Int = seconds) {
    None(0),
    Smart(3, savedValue = -1),
    One(1),
    Two(2),
    Three(3),
    Four(4),
    Five(5),
    Ten(10),
    Fifteen(15),
    Twenty(20);

    companion object {
        const val SMART_TARGET_SECONDS = 15
    }
}

enum class LiveBufferSize(val seconds: Int) {
    Small(30), Default(50), Large(70), ExtraLarge(90);

    val durationMs get() = seconds * 1000
}

enum class AdaptiveBufferTarget(val milliseconds: Int) {
    Standard(22_500), Higher(25_000);

    companion object {
        val Default = Higher
    }
}

enum class AdaptiveBufferSpeed(val slowdownPercent: Int) {
    Speed0950(5), Speed0970(3);

    val multiplier get() = (100 - slowdownPercent) / 100f

    companion object {
        val Default = Speed0950
    }
}

enum class LiveForwardSkip(val seconds: Int) {
    Fifteen(15), Thirty(30), Sixty(60);

    val durationMs get() = seconds * 1_000L
}

const val DEFAULT_REWIND_HISTORY_MINUTES = 120
val RewindHistoryMinutes = listOf(30, 60, 120)
