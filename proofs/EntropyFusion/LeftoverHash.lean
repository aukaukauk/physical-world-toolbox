import Mathlib

/-!
# Leftover Hash Lemma（带旁信息）

概率都写成有限和。`p w x` 是「对手看到 `w`、秘密是 `x`」的概率，`g w` 是对手看到 `w` 时
最可能的那个 `x` 的概率（上界），`∑ g` 就是对手猜中整个秘密的概率，即 `2^(−平均最小熵)`。
-/

open Finset

namespace EntropyFusion

variable {S W X Y : Type*} [Fintype S] [Fintype W] [Fintype X] [Fintype Y]
  [DecidableEq X] [DecidableEq Y]

/-- 对手看到 `w`、哈希值是 `y` 的概率（种子固定为 `s`）。 -/
def hashed (h : S → X → Y) (p : W → X → ℝ) (s : S) (w : W) (y : Y) : ℝ :=
  ∑ x, if h s x = y then p w x else 0

omit [Fintype S] [Fintype W] [DecidableEq X] in
theorem hashed_sum (h : S → X → Y) (p : W → X → ℝ) (s : S) (w : W) :
    ∑ y, hashed h p s w y = ∑ x, p w x := by
  unfold hashed
  rw [sum_comm]
  simp

omit [Fintype S] [Fintype W] [DecidableEq X] in
theorem hashed_sq_sum (h : S → X → Y) (p : W → X → ℝ) (s : S) (w : W) :
    ∑ y, hashed h p s w y ^ 2 = ∑ x, ∑ x', if h s x = h s x' then p w x * p w x' else 0 := by
  unfold hashed
  simp only [sq, sum_mul_sum]
  rw [sum_comm]
  refine sum_congr rfl fun x _ => ?_
  rw [sum_comm]
  refine sum_congr rfl fun x' _ => ?_
  simp only [ite_mul, zero_mul, mul_ite, mul_zero]
  rw [sum_ite_eq]
  simp only [mem_univ, if_true]

omit [Fintype W] in
/-- 碰撞概率：对种子取和以后，平方偏差不超过 `|S| · ∑ₓ p²`。 -/
theorem collision_bound (h : S → X → Y) [Nonempty Y]
    (huniv : ∀ x x', x ≠ x' → (#{s | h s x = h s x'} : ℝ) * Fintype.card Y = Fintype.card S)
    (p : W → X → ℝ) (hp : ∀ w x, 0 ≤ p w x) (w : W) :
    ∑ s, ∑ y, (hashed h p s w y - (∑ x, p w x) / Fintype.card Y) ^ 2
      ≤ Fintype.card S * ∑ x, p w x ^ 2 := by
  set P := ∑ x, p w x with hP
  set M : ℝ := (Fintype.card Y : ℝ) with hM
  have hM0 : 0 < M := by rw [hM]; exact_mod_cast Fintype.card_pos
  have h1 : ∀ s, ∑ y, (hashed h p s w y - P / M) ^ 2
      = ∑ x, ∑ x', (if h s x = h s x' then p w x * p w x' else 0) - P ^ 2 / M := by
    intro s
    have e : ∀ y, (hashed h p s w y - P / M) ^ 2
        = hashed h p s w y ^ 2 - 2 * (P / M) * hashed h p s w y + (P / M) ^ 2 := by intro y; ring
    simp only [e, sum_add_distrib, sum_sub_distrib, ← mul_sum, hashed_sum, hashed_sq_sum,
      sum_const, card_univ, nsmul_eq_mul, ← hP, ← hM]
    field_simp
    ring
  simp only [h1, sum_sub_distrib, sum_const, card_univ, nsmul_eq_mul]
  have h2 : ∑ s, ∑ x, ∑ x', (if h s x = h s x' then p w x * p w x' else 0)
      ≤ ∑ x, ∑ x', ((if x = x' then Fintype.card S * p w x ^ 2 else 0)
          + Fintype.card S / M * (p w x * p w x')) := by
    rw [sum_comm]
    refine sum_le_sum fun x _ => ?_
    rw [sum_comm]
    refine sum_le_sum fun x' _ => ?_
    have hpp := mul_nonneg (hp w x) (hp w x')
    rw [← sum_filter, sum_const, nsmul_eq_mul]
    by_cases hx : x = x'
    · subst hx
      have : 0 ≤ (Fintype.card S : ℝ) / M * (p w x * p w x) := by positivity
      simp [sq]
      linarith
    · rw [if_neg hx, zero_add, ← huniv x x' hx]
      apply le_of_eq
      field_simp
  have h3 : ∑ x, ∑ x', ((if x = x' then Fintype.card S * p w x ^ 2 else 0)
          + Fintype.card S / M * (p w x * p w x'))
      = Fintype.card S * ∑ x, p w x ^ 2 + Fintype.card S * (P ^ 2 / M) := by
    simp only [sum_add_distrib, sum_ite_eq, mem_univ, if_true, ← mul_sum, ← sum_mul, ← hP]
    ring
  linarith

/-- **Leftover Hash Lemma**：对手猜中秘密的概率不超过 `δ` 时，公开种子之后，
哈希值和「均匀、与对手所见无关」的差（统计距离的两倍）不超过 `√(|Y| · δ)`。 -/
theorem leftover_hash [Nonempty S] [Nonempty Y] (h : S → X → Y)
    (huniv : ∀ x x', x ≠ x' → (#{s | h s x = h s x'} : ℝ) * Fintype.card Y = Fintype.card S)
    (p : W → X → ℝ) (hp : ∀ w x, 0 ≤ p w x) (hp1 : ∑ w, ∑ x, p w x ≤ 1)
    (g : W → ℝ) (hg : ∀ w x, p w x ≤ g w) (hg0 : ∀ w, 0 ≤ g w) (δ : ℝ) (hδ : ∑ w, g w ≤ δ) :
    ∑ s, ∑ w, ∑ y, |hashed h p s w y / Fintype.card S
        - (∑ x, p w x) / (Fintype.card S * Fintype.card Y)|
      ≤ √(Fintype.card Y * δ) := by
  set M : ℝ := (Fintype.card Y : ℝ) with hM
  set N : ℝ := (Fintype.card S : ℝ) with hN
  have hM0 : 0 < M := by rw [hM]; exact_mod_cast Fintype.card_pos
  have hN0 : 0 < N := by rw [hN]; exact_mod_cast Fintype.card_pos
  have hP0 : ∀ w, 0 ≤ ∑ x, p w x := fun w => sum_nonneg fun x _ => hp w x
  -- 先固定 w
  have key : ∀ w, ∑ s, ∑ y, |hashed h p s w y - (∑ x, p w x) / M|
      ≤ N * √(M * (g w * ∑ x, p w x)) := by
    intro w
    have hsq : ∑ x, p w x ^ 2 ≤ g w * ∑ x, p w x := by
      rw [mul_sum]
      refine sum_le_sum fun x _ => ?_
      rw [sq]
      exact mul_le_mul_of_nonneg_right (hg w x) (hp w x)
    have cs := sq_sum_le_card_mul_sum_sq (s := (univ : Finset (S × Y)))
      (f := fun z => |hashed h p z.1 w z.2 - (∑ x, p w x) / M|)
    simp only [sq_abs, card_univ, Fintype.card_prod, Nat.cast_mul] at cs
    rw [Fintype.sum_prod_type, Fintype.sum_prod_type, ← hM, ← hN] at cs
    have cb := collision_bound h huniv p hp w
    rw [← hM, ← hN] at cb
    have : (∑ s, ∑ y, |hashed h p s w y - (∑ x, p w x) / M|) ^ 2
        ≤ (N * √(M * (g w * ∑ x, p w x))) ^ 2 := by
      rw [mul_pow, Real.sq_sqrt (by have := hg0 w; have := hP0 w; positivity)]
      calc _ ≤ N * M * (N * ∑ x, p w x ^ 2) := cs.trans (by gcongr)
        _ ≤ N * M * (N * (g w * ∑ x, p w x)) := by gcongr
        _ = _ := by ring
    exact le_of_sq_le_sq this (by positivity)
  have step : ∑ s, ∑ w, ∑ y, |hashed h p s w y / N - (∑ x, p w x) / (N * M)|
      = ∑ w, (∑ s, ∑ y, |hashed h p s w y - (∑ x, p w x) / M|) / N := by
    rw [sum_comm]
    refine sum_congr rfl fun w _ => ?_
    generalize ∑ x, p w x = P
    rw [sum_div]
    refine sum_congr rfl fun s _ => ?_
    rw [sum_div]
    refine sum_congr rfl fun y _ => ?_
    rw [show hashed h p s w y / N - P / (N * M) = (hashed h p s w y - P / M) / N by field_simp,
      abs_div, abs_of_pos hN0]
  rw [step]
  calc ∑ w, (∑ s, ∑ y, |hashed h p s w y - (∑ x, p w x) / M|) / N
      ≤ ∑ w, √(M * (g w * ∑ x, p w x)) := by
        refine sum_le_sum fun w _ => ?_
        rw [div_le_iff₀ hN0, mul_comm]
        exact key w
    _ = √M * ∑ w, √(g w) * √(∑ x, p w x) := by
        rw [mul_sum]
        refine sum_congr rfl fun w _ => ?_
        rw [Real.sqrt_mul hM0.le, Real.sqrt_mul (hg0 w)]
    _ ≤ √M * (√(∑ w, g w) * √(∑ w, ∑ x, p w x)) := by
        gcongr
        exact Real.sum_sqrt_mul_sqrt_le _ hg0 hP0
    _ ≤ √M * (√δ * 1) := by
        gcongr
        exact Real.sqrt_le_one.mpr hp1
    _ = √(M * δ) := by rw [mul_one, Real.sqrt_mul hM0.le]

end EntropyFusion
