package app.toque.core.machine

import app.toque.core.protocol.Direction

/**
 * Adapts Smart-only [JobSpec]s to run on Connect (`ConnectCodec`) within existing [SafetyPolicy] limits.
 */
object ConnectPrograms {
    fun forConnect(spec: JobSpec): JobSpec {
        if (spec.phases.none { it.setting.program != null || it.setting.smartLevel != null || it.setting.programCelsius != null }) {
            return spec
        }
        return spec.copy(
            kind = JobKind.MANUAL,
            phases = spec.phases.map { ph ->
                val s = ph.setting
                ph.copy(setting = s.copy(
                    operation = Programs.manualOperation(s.speed, s.temperatureLevel),
                    program = null,
                    smartLevel = null,
                    programCelsius = null,
                    direction = if (s.speed == 0) Direction.CLOCKWISE else s.direction,
                ))
            },
        )
    }
}
