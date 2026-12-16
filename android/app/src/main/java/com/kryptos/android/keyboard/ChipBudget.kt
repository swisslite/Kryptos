package com.kryptos.android.keyboard

object ChipBudget {

    class Split(val profile: Int, val contact: Int, val profileIconOnly: Boolean)

    fun split(available: Int, wantProfile: Int, wantContact: Int, minProfileText: Int): Split {
        val half = available / 2
        val profile: Int
        val contact: Int
        when {
            wantProfile + wantContact <= available -> { profile = wantProfile; contact = wantContact }
            wantProfile <= half -> { profile = wantProfile; contact = available - wantProfile }
            wantContact <= half -> { contact = wantContact; profile = available - wantContact }
            else -> { profile = half; contact = available - half }
        }
        val iconOnly = profile < wantProfile && profile < minProfileText
        return Split(profile, if (iconOnly) available else contact, iconOnly)
    }
}
