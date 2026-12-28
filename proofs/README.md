# 随机数的形式化证明

用 Lean 4 和 Mathlib 证明「随机数」的算法：对手只要没拿全可信的数据，就不能预测结果，也不能把结果往某个方向推。

## 算法

每个传感器的数据切成固定长度的块，采满并通过健康检测的块按固定位置拼成 `n` 位的 `X`，其余位置填零。种子 `S`（`256 + n` 位）是公开的，随应用发布；`R`（256 位）每次向系统要。

```
密钥 = Toeplitz(S, X) ⊕ R
结果 = 密钥 mod N
```

至少两块可信的数据进了哈希才算数，这样任何一块被拿下，都还剩一块。

应用里的位置（`app/src/main/java/dev/toolbox/feature/noiserng/`）：

- `ToeplitzHash.kt` 是哈希，`Fusion.kt` 是上面第一行，`NoiseDraws.kt` 是取余；
- `BlockLayout.kt` 是块的固定位置：5 种传感器各 2 块可信数据，一共 10 块，`n` = 77824；
- 种子是 `app/src/main/res/raw/noiserng_seed.bin`，由 `openssl rand` 生成一次，之后不再改。

`EntropyFusion/Vector.lean` 用定理里的 `toeplitz` 算了一组数据，应用的 `ToeplitzHashTest` 算同一组，结果必须相同。

## 对手能做什么

`Model.lean` 里的 `Attack`：

- 看着种子制定策略；
- 边看边决定截获哪些块，被截获的块随便填；
- 决定哪些块进哈希（等于决定什么时候停）；
- 决定 `R`；
- 知道一些其他信息 `v`，`v` 和数据、数据块之间都可以相关；
- 知道采集过程泄露的东西，例如每块的检测过没过。

唯一的限制：他的决定只能依据他看得到的东西。

## 证了什么

| 定理 | 内容 |
|---|---|
| `card_toeplitz_collision` | 两个不同的输入，哈希撞上的概率恰好是 2⁻ᵐ（`m` 是输出位数，这里是 256） |
| `place_injective` | 数据不同，拼出来的输入就不同 |
| `leftover_hash` | 带旁信息的 Leftover Hash Lemma |
| `alive_of_two` | 两块规则：两块可信数据进了哈希、对手至多拿下一块，就一定还剩一块 |
| `few_bad_seeds` | 坏种子数量的一般上界，参数可调 |
| `public_seed` | 至多 16 块可信数据、至多泄露 2¹⁶ 种情况时，除了至多 2⁻⁵³ 的坏种子，对任何策略都成立：结果落进任意 `c` 个指定值的概率和 `c/N` 差不到 2⁻⁶⁴ + c·2⁻²⁵⁶ |
| `public_seed_guess` | 上一条的推论：猜中结果的概率不超过 1/N + 2⁻⁶⁴ + 2⁻²⁵⁶ |
| `steer_bound_of_system_random` | 反过来，传感器全部失守、只有 `R` 是好的：和 `c/N` 差不到 c·2⁻²⁵⁶ |
| `guessProb_of_independent` | 各块互相独立时，下面第一条前提就是单块的最小熵 |

## 当作前提的

传感器这道保险（`public_seed`）：

- 每块可信数据，在对手知道其他一切之后，一次猜中的概率仍不超过 2⁻⁵¹²。程序里用统计方法估计，估计可能偏高。
- 对手不能影响没被他控制的块：它们的分布不随种子变。
- 公开种子当初是随机选的。坏种子的集合由数据的分布决定，换一种环境、多生成一次，都要各算一份 2⁻⁵³。同一个种子重复使用时，其他几次的原始数据算在 `v` 里。

系统随机数这道保险（`steer_bound_of_system_random`）：

- `R` 均匀，并且和对手知道的一切独立。系统随机数由算法展开得来，所以这一条还依赖那个算法没被破解。

两道都需要：

- 应用里的 Kotlin 代码和这里的定义一致，手机系统没有被攻破。

## 检查

装好 [elan](https://github.com/leanprover/elan) 以后，在这个目录里运行：

```
lake exe cache get
lake build
```

`EntropyFusion/Audit.lean` 会列出主要定理用到的公理，应当只有 `propext`、`Classical.choice`、`Quot.sound`。
