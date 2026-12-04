package dev.toolbox.core.audio

/**
 * 声音生成器：[AudioOutput] 在自己的音频线程上反复调用 [render]，每次要下一段 PCM。
 *
 * 写法约定（音频线程上跑，慢一点就会断音）：
 * - **不分配内存、不加锁等待、不做 IO、不打日志。** 缓冲区、查表在构造时准备好。
 * - **参数从别的线程改**（页面上点了「+」）：放在 `@Volatile` 字段里，[render] 开头读一次，这一段里不变。
 *   频率这类要连续变化的参数，生成器自己保持相位连续（只改相位增量，不重置相位），改频率就不会爆音。
 *   换波形、换噪声类型这类不连续的切换，生成器自己做 10–20 ms 的交叉淡变。
 * - **时间按采样位置算，不按墙上时间算**：节拍、扫频、脉冲的位置都用 `startFrame + i` 推，
 *   不要用 `System.nanoTime()` 或 `delay()`（会抖、会漂）。要知道某一帧什么时候从扬声器里出来，
 *   用 [AudioOutput.frameToNanos]。
 * - 不用管淡入淡出和总音量：[AudioOutput] 在开始、停止时自己淡入淡出，总音量 [AudioOutput.gain] 也由它平滑地乘上去。
 *   输出超出 −1..1 的部分会被削掉。
 */
fun interface AudioGenerator {

    /**
     * 写 [frames] 帧到 [out] 的开头。单声道时 `out[i]` 是第 i 帧；立体声时左右交错（L R L R …），
     * 一共 `frames × 声道数` 个值。值的范围 −1..1（满幅）。
     *
     * @param startFrame 这一段第一帧在整条流里的帧号：开始播放的第一帧是 0，之后连续递增，不跳号。
     */
    fun render(out: FloatArray, frames: Int, startFrame: Long)
}
