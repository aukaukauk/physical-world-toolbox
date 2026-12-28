# 噪声随机数的形式化证明

用 Lean 4 和 Mathlib 证明「噪声随机数」的算法：只要没有截获或控制足够多的数据源，就不能预测结果，也不能把结果往某个方向推。

## 算法

每个数据源在输入里占固定的一段，合起来是 `n` 位的 `X`。采集结束以后再向系统要随机数：种子 `S`（`256 + n` 位）和 `R`（256 位）。

```
密钥 = Toeplitz(S, X) ⊕ R
结果 = 密钥 mod N
```

## 证了什么

| 定理 | 内容 |
|---|---|
| `card_toeplitz_collision` | 两个不同的输入，哈希撞上的概率恰好是 2⁻ᵐ（`m` 是输出位数，这里是 256） |
| `assemble_injective` | 没被截获的数据不同，拼出来的输入就不同 |
| `leftover_hash` | 带旁信息的 Leftover Hash Lemma |
| `steer_bound` | 一批源被截获、被操控，系统随机数也由对手决定；剩下的源合计还有 512 位最小熵时，结果落进任意 `c` 个指定值的概率和 `c/N` 差不到 2⁻¹²⁹ + c·2⁻²⁵⁶ |
| `guess_bound` | 上一条的推论：对手猜中结果的概率不超过 1/N + 2⁻¹²⁹ + 2⁻²⁵⁶ |
| `steer_bound_of_system_random` | 反过来，传感器全部失守、只有 `R` 是好的：和 `c/N` 差不到 c·2⁻²⁵⁶ |

`steer_bound` 里对手可以先看到种子，再决定被控制的传感器填什么、想让结果落在哪里。

## 没有证、当作前提的

- 剩下的源真的有 512 位最小熵。程序里用统计方法估计，估计可能偏高。
- `steer_bound` 要求没被截获的源互相独立，也和对手手里的信息独立。
- 种子 `S` 均匀，并且和没被截获的数据独立。
- `steer_bound_of_system_random` 要求 `R` 均匀，并且和对手知道的一切独立。
- 应用里的 Kotlin 代码和这里的定义一致。

## 检查

装好 [elan](https://github.com/leanprover/elan) 以后，在这个目录里运行：

```
lake exe cache get
lake build
```

`EntropyFusion/Audit.lean` 会列出主要定理用到的公理，应当只有 `propext`、`Classical.choice`、`Quot.sound`。
