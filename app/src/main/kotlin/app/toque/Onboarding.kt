package app.toque

/** Persisted navigation uses names so adding a step never changes saved positions. */
enum class SetupStep {
    WELCOME, ROBOT, CHECK, KNOB, WIFI, RECIPES, CONNECTIONS, FINISH;

    companion object {
        // Resume on the step that now includes the retired step's controls.
        fun read(key: String) = when (key) {
            "MODE" -> ROBOT
            "SYNC" -> RECIPES
            else -> values().firstOrNull { it.name == key } ?: WELCOME
        }

        /** A model selected for simulation does not imply a physical knob. */
        fun hasKnob(mode: Prefs.Mode, robot: Boolean) = mode != Prefs.Mode.DEMO && robot

        fun sequence(mode: Prefs.Mode, robot: Boolean) = values().filter {
            (it != CHECK || mode == Prefs.Mode.HARDWARE) && (it != KNOB || hasKnob(mode, robot))
        }
    }
}

enum class SetupState { LEGACY, ACTIVE, PAUSED, COMPLETE }
