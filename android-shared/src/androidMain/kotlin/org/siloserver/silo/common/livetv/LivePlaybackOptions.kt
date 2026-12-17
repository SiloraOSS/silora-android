package org.siloserver.silo.common.livetv

// Smart and Four share a deadline but must remain distinct in saved preferences.
enum class LivePlaybackBuffer(val seconds: Int, val savedValue: Int = seconds) {
    None(0),
    Smart(4, savedValue = -1),
    One(1),
    Two(2),
    Three(3),
    Four(4),
    Five(5),
    Ten(10),
    Fifteen(15),
    Twenty(20),
}

enum class LiveBufferSize(val seconds: Int) {
    Small(30), Default(50), Large(70), ExtraLarge(90);

    val durationMs get() = seconds * 1000
}

enum class LiveForwardSkip(val seconds: Int) {
    Fifteen(15), Thirty(30), Sixty(60);

    val durationMs get() = seconds * 1_000L
}

val RewindHistoryMinutes = listOf(30, 60, 120)
