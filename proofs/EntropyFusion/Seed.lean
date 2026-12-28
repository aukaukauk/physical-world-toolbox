import EntropyFusion.Model

/-!
# 随便一个公开种子平均有多差
-/

open Finset

namespace EntropyFusion

variable {ι : Type*} [Fintype ι] [DecidableEq ι] {width : ι → ℕ} {n N : ℕ}
variable {V L : Type*} [Fintype V] [Fintype L] [DecidableEq L]

/-- 泄露 `|L|` 种情况，最多让猜中的概率变成 `|L|` 倍；种子平均下来的误差由此算出。 -/
theorem sum_seedError_le (pos : (Σ i, Fin (width i)) ≃ Fin n) {P : V → Data width → ℝ}
    (hP : ∀ v x, 0 ≤ P v x) (hP1 : ∑ v, ∑ x, P v x = 1) (ℓ : V → Data width → L)
    (G : Finset ι) (δ : ℝ) (hδ : ∀ i ∈ G, guessProb P i ≤ δ) :
    ∑ s, seedError pos P ℓ G s
      ≤ 2 ^ (256 + n) * (#G * √(2 ^ 256 * (Fintype.card L * δ)) / 2) := by
  have cS : (Fintype.card (Bits (256 + n)) : ℝ) = 2 ^ (256 + n) := card_bits _
  have cY : (Fintype.card (Bits 256) : ℝ) = 2 ^ 256 := card_bits _
  have each : ∀ i ∈ G, ∑ s, ∑ w, ∑ y, |hashed (blockHash pos i) (viewed P ℓ i) s w y
      - (∑ b, viewed P ℓ i w b) / 2 ^ 256| ≤ 2 ^ (256 + n) * √(2 ^ 256 * (Fintype.card L * δ)) := by
    intro i hi
    have huniv : ∀ x x', x ≠ x' → (#{s | blockHash pos i s x = blockHash pos i s x'} : ℝ)
        * Fintype.card (Bits 256) = Fintype.card (Bits (256 + n)) := by
      intro x x' hx
      rw [cS, cY]
      exact_mod_cast card_toeplitz_collision (m := 256)
        ((place_injective pos).ne ((Pi.single_injective i).ne hx))
    have L1 := leftover_hash (blockHash pos i) huniv (viewed P ℓ i) (viewed_nonneg hP ℓ i)
      (by
        have := sum_viewed ℓ i (fun v _ x => P v x)
        rw [hP1] at this
        exact this.symm.le)
      (fun w => if w.2.2 i = 0
        then univ.sup' univ_nonempty (fun b => P w.1 (Function.update w.2.2 i b)) else 0)
      (by
        intro w b
        unfold viewed
        by_cases hz : w.2.2 i = 0
        · have hle := le_sup' (fun b => P w.1 (Function.update w.2.2 i b)) (mem_univ b)
          simp only [hz, true_and, if_true]
          split
          · exact hle
          · exact (hP _ _).trans hle
        · simp [hz])
      (by
        intro w
        split
        · exact (hP _ _).trans
            (le_sup' (fun b => P w.1 (Function.update w.2.2 i b)) (mem_univ 0))
        · exact le_rfl)
      (Fintype.card L * δ)
      (by
        simp only [Fintype.sum_prod_type, sum_const, card_univ, nsmul_eq_mul]
        rw [← mul_sum]
        exact mul_le_mul_of_nonneg_left (hδ i hi) (Nat.cast_nonneg _))
    rw [cS, cY] at L1
    have hS : (0 : ℝ) < 2 ^ (256 + n) := by positivity
    have e : ∑ s, ∑ w, ∑ y, |hashed (blockHash pos i) (viewed P ℓ i) s w y / 2 ^ (256 + n)
          - (∑ b, viewed P ℓ i w b) / (2 ^ (256 + n) * 2 ^ 256)|
        = (∑ s, ∑ w, ∑ y, |hashed (blockHash pos i) (viewed P ℓ i) s w y
          - (∑ b, viewed P ℓ i w b) / 2 ^ 256|) / 2 ^ (256 + n) := by
      simp only [sum_div (s := (univ : Finset (Bits (256 + n)))),
        sum_div (s := (univ : Finset (V × L × Data width))),
        sum_div (s := (univ : Finset (Bits 256)))]
      refine sum_congr rfl fun s _ => sum_congr rfl fun w _ => sum_congr rfl fun y _ => ?_
      generalize ∑ b, viewed P ℓ i w b = Q
      generalize hashed (blockHash pos i) (viewed P ℓ i) s w y = H
      rw [mul_comm ((2 : ℝ) ^ (256 + n)), ← div_div, ← sub_div, abs_div, abs_of_pos hS]
    rw [e, div_le_iff₀ hS, mul_comm] at L1
    exact L1
  unfold seedError
  rw [← sum_div, sum_comm]
  calc _ ≤ (∑ _i ∈ G, 2 ^ (256 + n) * √(2 ^ 256 * (Fintype.card L * δ))) / 2 := by
        gcongr with i hi
        exact each i hi
    _ = _ := by rw [sum_const, nsmul_eq_mul]; ring

omit [Fintype L] [DecidableEq L] in
/-- 各块独立、也和 `v` 独立时，单块的最小熵就是需要的那个条件。说明前面的条件确实能满足，
而且比「互相独立」弱。 -/
theorem guessProb_of_independent (q : V → ℝ) (hq : ∀ v, 0 ≤ q v) (hq1 : ∑ v, q v = 1)
    (p : (i : ι) → Bits (width i) → ℝ) (hp : ∀ i x, 0 ≤ p i x) (hp1 : ∀ i, ∑ x, p i x = 1)
    (i : ι) (δ : ℝ) (hδ : ∀ x, p i x ≤ δ) :
    guessProb (fun v (x : Data width) => q v * ∏ j, p j (x j)) i ≤ δ := by
  set r : (j : ι) → Bits (width j) → ℝ := fun j x =>
    if j = i then (if x = 0 then 1 else 0) else p j x with hr
  have hr0 : ∀ j x, 0 ≤ r j x := by
    intro j x
    simp only [hr]
    split
    · split <;> norm_num
    · exact hp j x
  have hr1 : ∑ z : Data width, ∏ j, r j (z j) = 1 := by
    rw [← Fintype.piFinset_univ, ← prod_univ_sum]
    refine prod_eq_one fun j _ => ?_
    by_cases h : j = i
    · simp [hr, h]
    · simp [hr, h, hp1]
  have hδ0 : 0 ≤ δ := (hp i 0).trans (hδ 0)
  unfold guessProb
  calc _ ≤ ∑ v, ∑ z : Data width, q v * (δ * ∏ j, r j (z j)) := by
        refine sum_le_sum fun v _ => sum_le_sum fun z _ => ?_
        have hR : 0 ≤ q v * (δ * ∏ j, r j (z j)) :=
          mul_nonneg (hq v) (mul_nonneg hδ0 (prod_nonneg fun j _ => hr0 j _))
        split
        · rename_i hz
          refine sup'_le _ _ fun b _ => mul_le_mul_of_nonneg_left ?_ (hq v)
          rw [← mul_prod_erase univ _ (mem_univ i),
            ← mul_prod_erase univ (fun j => r j (z j)) (mem_univ i)]
          have e1 : r i (z i) = 1 := by simp [hr, hz]
          have e2 : ∏ j ∈ univ.erase i, p j (Function.update z i b j)
              = ∏ j ∈ univ.erase i, r j (z j) := by
            refine prod_congr rfl fun j hj => ?_
            have hne := ne_of_mem_erase hj
            simp [hr, hne]
          rw [e1, one_mul, e2, Function.update_self]
          exact mul_le_mul_of_nonneg_right (hδ b) (prod_nonneg fun j _ => hr0 j _)
        · exact hR
    _ = δ := by simp only [← mul_sum, hr1, mul_one, ← sum_mul, hq1, one_mul]

end EntropyFusion
