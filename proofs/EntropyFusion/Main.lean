import EntropyFusion.Seed
import EntropyFusion.Steer

/-!
# 总定理

两道保险各一条：`public_seed`（传感器）和 `steer_bound_of_system_random`（系统随机数）。
-/

open Finset

namespace EntropyFusion

variable {ι : Type*} [Fintype ι] [DecidableEq ι] {width : ι → ℕ} {n N : ℕ}
variable {V L : Type*} [Fintype V] [Fintype L] [DecidableEq L]

/-- 误差超过 `ε` 的坏种子有多少（一般形式）。坏种子只由数据的分布决定，和对手的策略无关。 -/
theorem few_bad_seeds (pos : (Σ i, Fin (width i)) ≃ Fin n) {P : V → Data width → ℝ}
    (hP : ∀ v x, 0 ≤ P v x) (hP1 : ∑ v, ∑ x, P v x = 1) (ℓ : V → Data width → L)
    (G : Finset ι) (δ : ℝ) (hδ : ∀ i ∈ G, guessProb P i ≤ δ) (ε : ℝ) :
    (#{s | ε < seedError pos P ℓ G s} : ℝ) * ε
      ≤ 2 ^ (256 + n) * (#G * √(2 ^ 256 * (Fintype.card L * δ)) / 2) := by
  have h0 : ∀ s, 0 ≤ seedError pos P ℓ G s := fun s =>
    div_nonneg (sum_nonneg fun _ _ => sum_nonneg fun _ _ => sum_nonneg fun _ _ => abs_nonneg _)
      two_pos.le
  refine le_trans ?_ (sum_seedError_le pos hP hP1 ℓ G δ hδ)
  rw [← nsmul_eq_mul]
  refine (card_nsmul_le_sum _ _ ε fun s hs => ?_).trans
    (sum_le_sum_of_subset_of_nonneg (filter_subset _ _) fun s _ _ => h0 s)
  exact (by simpa using hs : ε < seedError pos P ℓ G s).le

theorem scale_up {B S : ℝ} (h : B * 2⁻¹ ^ 64 ≤ S * 2⁻¹ ^ 117) : B * 2 ^ 53 ≤ S := by
  have cancel : ∀ k : ℕ, (2 : ℝ)⁻¹ ^ k * 2 ^ k = 1 := fun k => by
    rw [← mul_pow, inv_mul_cancel₀ two_ne_zero, one_pow]
  have h' := mul_le_mul_of_nonneg_right h (pow_nonneg two_pos.le 117 : (0 : ℝ) ≤ 2 ^ 117)
  rw [mul_assoc, mul_assoc, cancel 117, mul_one,
    show (2 : ℝ) ^ 117 = 2 ^ 64 * 2 ^ 53 from pow_add 2 64 53, ← mul_assoc (2⁻¹ ^ 64),
    cancel 64, one_mul] at h'
  exact h'

/-- **定理一（传感器这道保险，种子公开）**。

至多 16 块可信数据，采集过程至多泄露 `2¹⁶` 种情况；每块在对手知道其他一切之后，仍然
只有 `2⁻⁵¹²` 的机会被一次猜中。那么除了至多 `2⁻⁵³` 的坏种子，**对任何策略**都成立：
只要对手至少留下一块没拿到，他让结果落进任意 `c` 个指定值的概率和瞎猜的 `c / N`
差不到 `2⁻⁶⁴ + c · 2⁻²⁵⁶`。

策略可以看着种子定，可以边看边决定截获谁、填什么、什么时候停，系统随机数也归他定。 -/
theorem public_seed (pos : (Σ i, Fin (width i)) ≃ Fin n) {P : V → Data width → ℝ}
    (hP : ∀ v x, 0 ≤ P v x) (hP1 : ∑ v, ∑ x, P v x = 1) (ℓ : V → Data width → L)
    (hL : Fintype.card L ≤ 2 ^ 16) (G : Finset ι) (hG : #G ≤ 16)
    (h512 : ∀ i ∈ G, guessProb P i ≤ 2⁻¹ ^ 512) :
    ∃ Bad : Finset (Bits (256 + n)), #Bad * 2 ^ 53 ≤ 2 ^ (256 + n) ∧
      ∀ s ∉ Bad, ∀ {N : ℕ} (hN : 0 < N) (num : Bits 256 ≃ Fin (2 ^ 256))
        (T : Attack V L width N) (c : ℕ), (∀ v l x, #(T.act v l x).target = c) →
        |winProb hN num pos P ℓ G s T - safeProb P ℓ G T * ((c : ℝ) / N)|
          ≤ (2 : ℝ)⁻¹ ^ 64 + (c : ℝ) / 2 ^ 256 := by
  classical
  refine ⟨univ.filter fun s => (2 : ℝ)⁻¹ ^ 64 < seedError pos P ℓ G s, ?_, ?_⟩
  · have h := few_bad_seeds pos hP hP1 ℓ G _ h512 (2⁻¹ ^ 64)
    have hL' : (Fintype.card L : ℝ) ≤ 2 ^ 16 := by exact_mod_cast hL
    have hG' : (#G : ℝ) ≤ 16 := by exact_mod_cast hG
    have hsqrt : √((2 : ℝ) ^ 256 * (Fintype.card L * 2⁻¹ ^ 512)) ≤ 2⁻¹ ^ 120 := by
      refine Real.sqrt_le_iff.mpr ⟨by positivity, ?_⟩
      calc (2 : ℝ) ^ 256 * (Fintype.card L * 2⁻¹ ^ 512)
          ≤ 2 ^ 256 * (2 ^ 16 * 2⁻¹ ^ 512) := by gcongr
        _ = (2⁻¹ ^ 120) ^ 2 := by
          rw [show (2 : ℝ)⁻¹ ^ 512 = 2⁻¹ ^ 272 * 2⁻¹ ^ 240 by rw [← pow_add], ← mul_assoc,
            ← mul_assoc, ← pow_add, ← mul_pow, mul_inv_cancel₀ two_ne_zero, one_pow, one_mul,
            ← pow_mul]
    have h2 : (#{s | (2 : ℝ)⁻¹ ^ 64 < seedError pos P ℓ G s} : ℝ) * 2⁻¹ ^ 64
        ≤ 2 ^ (256 + n) * 2⁻¹ ^ 117 := by
      refine h.trans (mul_le_mul_of_nonneg_left ?_ (pow_nonneg two_pos.le _))
      calc _ ≤ (16 : ℝ) * 2⁻¹ ^ 120 / 2 := div_le_div_of_nonneg_right
            (mul_le_mul hG' hsqrt (Real.sqrt_nonneg _) (by norm_num)) two_pos.le
        _ = 2⁻¹ ^ 117 := by norm_num
    have h3 := scale_up h2
    refine (Nat.cast_le (α := ℝ)).mp ?_
    rw [Nat.cast_mul, Nat.cast_pow, Nat.cast_pow, Nat.cast_ofNat]
    exact h3
  · intro s hs N hN num T c hc
    have hs' : seedError pos P ℓ G s ≤ 2⁻¹ ^ 64 := by simpa using hs
    exact (abs_win_sub_le hN num pos hP hP1 ℓ G s T c hc).trans (add_le_add hs' le_rfl)

/-- **推论（猜一个数）**：同样的条件下，对手没拿全、却猜中结果的概率
不超过 `1/N + 2⁻⁶⁴ + 2⁻²⁵⁶`。 -/
theorem public_seed_guess (pos : (Σ i, Fin (width i)) ≃ Fin n) {P : V → Data width → ℝ}
    (hP : ∀ v x, 0 ≤ P v x) (hP1 : ∑ v, ∑ x, P v x = 1) (ℓ : V → Data width → L)
    (hL : Fintype.card L ≤ 2 ^ 16) (G : Finset ι) (hG : #G ≤ 16)
    (h512 : ∀ i ∈ G, guessProb P i ≤ 2⁻¹ ^ 512) :
    ∃ Bad : Finset (Bits (256 + n)), #Bad * 2 ^ 53 ≤ 2 ^ (256 + n) ∧
      ∀ s ∉ Bad, ∀ {N : ℕ} (hN : 0 < N) (num : Bits 256 ≃ Fin (2 ^ 256))
        (T : Attack V L width N), (∀ v l x, #(T.act v l x).target = 1) →
        winProb hN num pos P ℓ G s T ≤ (1 : ℝ) / N + 2⁻¹ ^ 64 + 1 / 2 ^ 256 := by
  classical
  obtain ⟨Bad, hB, h⟩ := public_seed pos hP hP1 ℓ hL G hG h512
  refine ⟨Bad, hB, fun s hs N hN num T hT => ?_⟩
  have h1 := (abs_le.mp (h s hs hN num T 1 hT)).2
  have h2 : safeProb P ℓ G T ≤ 1 := by
    rw [← hP1]
    refine sum_le_sum fun v _ => sum_le_sum fun x _ => ?_
    split
    · exact le_rfl
    · exact hP v x
  have h3 : safeProb P ℓ G T * (((1 : ℕ) : ℝ) / N) ≤ ((1 : ℕ) : ℝ) / N :=
    mul_le_of_le_one_left (by positivity) h2
  rw [Nat.cast_one] at h1 h3
  linarith

/-- **定理二（系统随机数这道保险）**。全部传感器都被截获、被操控也没关系：`V` 是对手知道的一切，
哈希的结果 `z` 随便他定，只要最后异或的 `r` 是均匀的、和这些无关，
结果落进任意 `c` 个指定的值的概率和 `c / N` 差不到 `c · 2⁻²⁵⁶`。 -/
theorem steer_bound_of_system_random
    (q : V → ℝ) (hq : ∀ v, 0 ≤ q v) (hq1 : ∑ v, q v = 1) (z : V → Bits 256)
    (hN : 0 < N) (num : Bits 256 ≃ Fin (2 ^ 256)) (c : ℕ)
    (A : V → Finset (Fin N)) (hA : ∀ v, #(A v) = c) :
    |(∑ v, ∑ r : Bits 256, if output hN num (z v + r) ∈ A v then q v / 2 ^ 256 else 0) - (c : ℝ) / N|
      ≤ (c : ℝ) / 2 ^ 256 := by
  have e : ∀ v, (∑ r : Bits 256, if output hN num (z v + r) ∈ A v then q v / 2 ^ 256 else 0)
      = q v * ((#{y | output hN num y ∈ A v} : ℝ) / 2 ^ 256) := by
    intro v
    refine (Equiv.sum_comp (Equiv.addLeft (z v))
      (fun y => if output hN num y ∈ A v then q v / 2 ^ 256 else (0 : ℝ))).trans ?_
    rw [← sum_filter, sum_const, nsmul_eq_mul]
    ring
  have e' : (c : ℝ) / N = ∑ v, q v * (c / N) := by rw [← sum_mul, hq1, one_mul]
  simp only [e]
  rw [e', ← sum_sub_distrib]
  simp only [← mul_sub]
  calc _ ≤ ∑ v, q v * ((c : ℝ) / 2 ^ 256) := by
        refine (abs_sum_le_sum_abs _ _).trans (sum_le_sum fun v _ => ?_)
        rw [abs_mul, abs_of_nonneg (hq v)]
        refine mul_le_mul_of_nonneg_left ?_ (hq v)
        have := output_card hN num (A v)
        rwa [hA v] at this
    _ = _ := by rw [← sum_mul, hq1, one_mul]

end EntropyFusion
