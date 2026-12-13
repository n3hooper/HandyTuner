// HandyTuner — Copyright (C) 2026 ElectricBits
// SPDX-License-Identifier: GPL-2.0-only
package com.electric.handytuner

/** Digital controller buttons, with Linux input codes as reported by the Odin's Xbox controller. */
enum class OdinButton(val label: String, val code: Int) {
    A("A", 304), B("B", 305), X("X", 307), Y("Y", 308),
    L1("L1", 310), R1("R1", 311),
    SELECT("Select", 314), START("Start", 315),
    L3("Left stick click", 317), R3("Right stick click", 318),
    M1("M1 (left paddle)", 306), M2("M2 (right paddle)", 309),
    UP("D-pad up", 544), DOWN("D-pad down", 545),
    LEFT("D-pad left", 546), RIGHT("D-pad right", 547);

    companion object {
        fun named(name: String?) = entries.firstOrNull { it.name == name }
    }
}
