package dev.toolbox.feature.sound

import dev.toolbox.core.source.audio.MicAudioSource

/** 测试用的校准存储：存在内存里，记下读写次数。同一个对象给两个 [SoundCalibration] 用，相当于 app 重启。 */
class InMemoryCalibrationStore(initial: Map<MicAudioSource, Float> = emptyMap()) : SoundCalibrationStore {
    val saved = initial.toMutableMap()
    var loads = 0
        private set
    var saves = 0
        private set

    override fun load(): Map<MicAudioSource, Float> {
        loads++
        return saved.toMap()
    }

    override fun save(source: MicAudioSource, offsetDb: Float) {
        saves++
        if (offsetDb == 0f) saved.remove(source) else saved[source] = offsetDb
    }
}
