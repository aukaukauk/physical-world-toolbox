import EntropyFusion.Toeplitz
import EntropyFusion.LeftoverHash
import EntropyFusion.Output

/-!
# 总定理：截获、操控一部分传感器以后还剩什么

- `ι` 是全部数据源，第 `i` 个源固定占 `width i` 位，位置由 `pos` 定死。
- `C` 是被对手拿下的源。对手知道它们的数据，而且可以**随便填**，填之前还能先看到种子 `s`。
- `r` 是最后异或进去的系统随机数。`steer_bound` 里它也交给对手随便定（等于假设系统随机数完全失守）；
  `steer_bound_of_system_random` 反过来，假设全部传感器失守、只有 `r` 是好的。
- `W` 是对手手里的其他信息，和没被截获的源独立。
-/

open Finset

namespace EntropyFusion

variable {ι : Type*} [Fintype ι] [DecidableEq ι] {width : ι → ℕ} {m n : ℕ}

/-- 没被截获的源的数据。 -/
abbrev Honest (width : ι → ℕ) (C : Finset ι) := (i : {i // i ∉ C}) → Bits (width i)

/-- 拼出哈希的输入：`C` 里的源用对手给的 `a`，其余用真实数据 `b`。 -/
def assemble (pos : (Σ i, Fin (width i)) ≃ Fin n) (C : Finset ι)
    (a : (i : ι) → Bits (width i)) (b : Honest width C) : Bits n :=
  fun t => if h : (pos.symm t).1 ∈ C then a _ (pos.symm t).2 else b ⟨_, h⟩ (pos.symm t).2

omit [Fintype ι] in
theorem assemble_split (pos : (Σ i, Fin (width i)) ≃ Fin n) (C : Finset ι)
    (a : (i : ι) → Bits (width i)) (b : Honest width C) :
    assemble pos C a b = assemble pos C 0 b + assemble pos C a 0 := by
  funext t
  by_cases h : (pos.symm t).1 ∈ C <;> simp [assemble, h]

omit [Fintype ι] in
/-- 真实数据不同，拼出来的输入就不同：位置固定，不会混淆。 -/
theorem assemble_injective (pos : (Σ i, Fin (width i)) ≃ Fin n) (C : Finset ι) :
    Function.Injective (assemble pos C 0) := by
  intro b b' h
  funext i j
  have read : ∀ c : Honest width C, assemble pos C 0 c (pos ⟨i, j⟩) = c i j := by
    intro c
    unfold assemble
    generalize hz : pos.symm (pos ⟨i, j⟩) = z
    rw [Equiv.symm_apply_apply] at hz
    subst hz
    exact dif_neg i.2
  rw [← read b, h, read b']

/-- 密钥 = Toeplitz(种子, 全部数据) ⊕ 系统随机数。 -/
def key (pos : (Σ i, Fin (width i)) ≃ Fin n) (C : Finset ι) (s : Bits (m + n))
    (a : (i : ι) → Bits (width i)) (b : Honest width C) (r : Bits m) : Bits m :=
  toeplitz s (assemble pos C a b) + r

/-- 总和为零的一组偏差，任取一部分加起来，不超过绝对值之和的一半。 -/
theorem abs_sum_ite_le {Y : Type*} [Fintype Y] (d : Y → ℝ) (hd : ∑ y, d y = 0)
    (E : Y → Prop) [DecidablePred E] :
    |∑ y, if E y then d y else 0| ≤ (∑ y, |d y|) / 2 := by
  have e : ∑ y, (if E y then d y else 0) = (∑ y, if E y then d y else -d y) / 2 := by
    have : ∑ y, (if E y then d y else -d y)
        = ∑ y, (2 * (if E y then d y else 0) - d y) := by
      refine sum_congr rfl fun y _ => ?_
      split <;> ring
    rw [this, sum_sub_distrib, hd, ← mul_sum]
    ring
  rw [e, abs_div, abs_two]
  gcongr
  refine (abs_sum_le_sum_abs _ _).trans (le_of_eq ?_)
  refine sum_congr rfl fun y _ => ?_
  split <;> simp

/-- **不能预测、也不能操控（一般形式）**：对手猜中没截获的数据的概率不超过 `δ`，
那么随便他挑什么事件 `E`（可以看着种子和自己的全部信息挑），发生的概率和密钥真正均匀时
差不到 `½√(2ᵐ δ)`。 -/
theorem event_bound {W : Type*} [Fintype W]
    (pos : (Σ i, Fin (width i)) ≃ Fin n) (C : Finset ι)
    (p : W → Honest width C → ℝ) (hp : ∀ w b, 0 ≤ p w b) (hp1 : ∑ w, ∑ b, p w b ≤ 1)
    (g : W → ℝ) (hg : ∀ w b, p w b ≤ g w) (hg0 : ∀ w, 0 ≤ g w) (δ : ℝ) (hδ : ∑ w, g w ≤ δ)
    (a : Bits (m + n) → W → (i : ι) → Bits (width i)) (r : Bits (m + n) → W → Bits m)
    (E : Bits (m + n) → W → Bits m → Prop) [∀ s w, DecidablePred (E s w)] :
    |(∑ s, ∑ w, ∑ b, if E s w (key pos C s (a s w) b (r s w)) then p w b / 2 ^ (m + n) else 0)
      - ∑ s, ∑ w, (∑ b, p w b) / 2 ^ (m + n) * (#{y | E s w y} / 2 ^ m)|
      ≤ √(2 ^ m * δ) / 2 := by
  classical
  set h : Bits (m + n) → Honest width C → Bits m := fun s b => toeplitz s (assemble pos C 0 b)
  have cS : (Fintype.card (Bits (m + n)) : ℝ) = 2 ^ (m + n) := by simp [ZMod.card]
  have cY : (Fintype.card (Bits m) : ℝ) = 2 ^ m := by simp [ZMod.card]
  have huniv : ∀ x x', x ≠ x' →
      (#{s | h s x = h s x'} : ℝ) * Fintype.card (Bits m) = Fintype.card (Bits (m + n)) := by
    intro x x' hx
    rw [cS, cY]
    exact_mod_cast card_toeplitz_collision ((assemble_injective pos C).ne hx)
  have L := leftover_hash h huniv p hp hp1 g hg hg0 δ hδ
  rw [cS, cY] at L
  set off : Bits (m + n) → W → Bits m := fun s w => toeplitz s (assemble pos C (a s w) 0) + r s w
  have hkey : ∀ s w b, key pos C s (a s w) b (r s w) = h s b + off s w := by
    intro s w b
    simp only [key, h, off]
    rw [assemble_split, toeplitz_add, add_assoc]
  set d : Bits (m + n) → W → Bits m → ℝ := fun s w y =>
    hashed h p s w y / 2 ^ (m + n) - (∑ b, p w b) / (2 ^ (m + n) * 2 ^ m)
  have hd : ∀ s w, ∑ y, d s w y = 0 := by
    intro s w
    simp only [d, sum_sub_distrib, ← sum_div, hashed_sum, sum_const, card_univ, nsmul_eq_mul, cY]
    field_simp
    ring
  have e1 : ∀ s w, (∑ b, if E s w (key pos C s (a s w) b (r s w)) then p w b / 2 ^ (m + n) else 0)
      = ∑ y, if E s w (y + off s w) then hashed h p s w y / 2 ^ (m + n) else 0 := by
    intro s w
    simp only [hkey, hashed, ← sum_filter]
    simp only [sum_filter, sum_div]
    have : ∀ y : Bits m, (if E s w (y + off s w) then
          ∑ b, (if h s b = y then p w b else 0) / 2 ^ (m + n) else 0)
        = ∑ b, if h s b = y then
            (if E s w (y + off s w) then p w b / 2 ^ (m + n) else 0) else 0 := by
      intro y
      split
      · refine sum_congr rfl fun b _ => ?_
        split <;> simp
      · simp
    simp only [this]
    rw [sum_comm]
    simp
  have e2 : ∀ s w, (∑ b, p w b) / 2 ^ (m + n) * (#{y | E s w y} / 2 ^ m)
      = ∑ y, if E s w (y + off s w) then (∑ b, p w b) / (2 ^ (m + n) * 2 ^ m) else 0 := by
    intro s w
    refine Eq.trans ?_ (Equiv.sum_comp (Equiv.addRight (off s w))
      (fun y => if E s w y then (∑ b, p w b) / (2 ^ (m + n) * 2 ^ m) else (0 : ℝ))).symm
    rw [← sum_filter, sum_const, nsmul_eq_mul]
    field_simp
  simp only [e1, e2, ← sum_sub_distrib]
  calc _ ≤ ∑ s, ∑ w, (∑ y, |d s w y|) / 2 := by
        refine (abs_sum_le_sum_abs _ _).trans (sum_le_sum fun s _ => ?_)
        refine (abs_sum_le_sum_abs _ _).trans (sum_le_sum fun w _ => ?_)
        refine le_trans (le_of_eq ?_) (abs_sum_ite_le (d s w) (hd s w) (fun y => E s w (y + off s w)))
        congr 1
        refine sum_congr rfl fun y _ => ?_
        split <;> simp [d]
    _ = (∑ s, ∑ w, ∑ y, |d s w y|) / 2 := by simp only [← sum_div]
    _ ≤ _ := by gcongr

/-- 各个源互相独立时，对手一次猜中全部没截获的数据的概率。 -/
def honestProb (C : Finset ι) (p : (i : ι) → Bits (width i) → ℝ) (b : Honest width C) : ℝ :=
  ∏ i : {i // i ∉ C}, p i (b i)

theorem honestProb_sum (C : Finset ι) (p : (i : ι) → Bits (width i) → ℝ)
    (hp1 : ∀ i ∉ C, ∑ x, p i x = 1) : ∑ b, honestProb C p b = 1 := by
  unfold honestProb
  rw [← Fintype.piFinset_univ, ← prod_univ_sum]
  exact prod_eq_one fun i _ => hp1 i i.2

theorem honestProb_le (C : Finset ι) (p : (i : ι) → Bits (width i) → ℝ) (k : ι → ℝ)
    (hp : ∀ i ∉ C, ∀ x, 0 ≤ p i x) (hk : ∀ i ∉ C, ∀ x, p i x ≤ 2 ^ (-k i)) (b : Honest width C) :
    honestProb C p b ≤ 2 ^ (-∑ i ∈ Cᶜ, k i) := by
  calc honestProb C p b ≤ ∏ i : {i // i ∉ C}, (2 : ℝ) ^ (-k i) :=
        prod_le_prod (fun i _ => hp i i.2 _) (fun i _ => hk i i.2 _)
    _ = 2 ^ (∑ i : {i // i ∉ C}, -k i) := (Real.rpow_sum_of_pos two_pos _ _).symm
    _ = _ := by
        rw [sum_neg_distrib]
        congr 2
        exact (sum_subtype Cᶜ (by simp) k).symm

/-- 把 256 位密钥读成一个整数再对 `N` 取余，得到最终结果。 -/
def output {N : ℕ} (hN : 0 < N) (num : Bits 256 ≃ Fin (2 ^ 256)) (y : Bits 256) : Fin N :=
  ⟨num y % N, Nat.mod_lt _ hN⟩

theorem output_card {N : ℕ} (hN : 0 < N) (num : Bits 256 ≃ Fin (2 ^ 256)) (A : Finset (Fin N)) :
    |(#{y | output hN num y ∈ A} : ℝ) / 2 ^ 256 - (#A : ℝ) / N| ≤ (#A : ℝ) / 2 ^ 256 := by
  have h := abs_output_event_sub_le (2 ^ 256) N (Nat.two_pow_pos 256) hN num A
  rw [Nat.cast_pow, Nat.cast_ofNat] at h
  exact h

/-- **定理一（传感器这道保险）**。源 `C` 全部被截获、被操控，连系统随机数 `r` 也由对手说了算；
只要剩下的源加起来还有 512 位最小熵，对手想让结果落进任意 `c` 个指定的值（可以看着种子临时改主意），
成功的概率和瞎猜的 `c / N` 差不到 `2⁻¹²⁹ + c · 2⁻²⁵⁶`。 -/
theorem steer_bound {W : Type*} [Fintype W]
    (pos : (Σ i, Fin (width i)) ≃ Fin n) (C : Finset ι)
    (p : (i : ι) → Bits (width i) → ℝ) (hp : ∀ i ∉ C, ∀ x, 0 ≤ p i x)
    (hp1 : ∀ i ∉ C, ∑ x, p i x = 1)
    (k : ι → ℝ) (hk : ∀ i ∉ C, ∀ x, p i x ≤ 2 ^ (-k i)) (h512 : 512 ≤ ∑ i ∈ Cᶜ, k i)
    (q : W → ℝ) (hq : ∀ w, 0 ≤ q w) (hq1 : ∑ w, q w = 1)
    (a : Bits (256 + n) → W → (i : ι) → Bits (width i)) (r : Bits (256 + n) → W → Bits 256)
    {N : ℕ} (hN : 0 < N) (num : Bits 256 ≃ Fin (2 ^ 256)) (c : ℕ)
    (A : Bits (256 + n) → W → Finset (Fin N)) (hA : ∀ s w, #(A s w) = c) :
    |(∑ s, ∑ w, ∑ b, if output hN num (key pos C s (a s w) b (r s w)) ∈ A s w
        then q w * honestProb C p b / 2 ^ (256 + n) else 0) - (c : ℝ) / N|
      ≤ (2 : ℝ)⁻¹ ^ 129 + (c : ℝ) / 2 ^ 256 := by
  classical
  have hP0 : ∀ b, 0 ≤ honestProb C p b := fun b => prod_nonneg fun i _ => hp i i.2 _
  have hPs := honestProb_sum C p hp1
  have hPle : ∀ b, honestProb C p b ≤ 2⁻¹ ^ 512 := fun b => by
    refine (honestProb_le C p k hp hk b).trans ?_
    calc (2 : ℝ) ^ (-∑ i ∈ Cᶜ, k i) ≤ 2 ^ (-(512 : ℝ)) :=
          Real.rpow_le_rpow_of_exponent_le one_le_two (by linarith)
      _ = 2⁻¹ ^ 512 := by
          rw [Real.rpow_neg zero_le_two, inv_pow]
          congr 1
          set_option exponentiation.threshold 600 in
          exact_mod_cast Real.rpow_natCast 2 512
  have key1 := event_bound (m := 256) pos C (fun w b => q w * honestProb C p b)
    (fun w b => mul_nonneg (hq w) (hP0 b)) (by simp only [← mul_sum, hPs, mul_one, hq1]; exact le_rfl)
    (fun w => q w * 2⁻¹ ^ 512) (fun w b => mul_le_mul_of_nonneg_left (hPle b) (hq w))
    (fun w => mul_nonneg (hq w) (by positivity)) (2⁻¹ ^ 512) (by rw [← sum_mul, hq1, one_mul])
    a r (fun s w y => output hN num y ∈ A s w)
  have hsqrt : √((2 : ℝ) ^ 256 * 2⁻¹ ^ 512) / 2 = 2⁻¹ ^ 129 := by
    rw [show (2 : ℝ) ^ 256 * 2⁻¹ ^ 512 = (2⁻¹ ^ 128) ^ 2 by
      rw [show (2 : ℝ)⁻¹ ^ 512 = 2⁻¹ ^ 256 * 2⁻¹ ^ 256 by rw [← pow_add], ← mul_assoc, ← mul_pow,
        mul_inv_cancel₀ two_ne_zero, one_pow, one_mul, ← pow_mul]]
    rw [Real.sqrt_sq (by positivity)]
    ring
  rw [hsqrt] at key1
  simp only [← mul_sum, hPs, mul_one] at key1
  have hS : ∑ _s : Bits (256 + n), ∑ w, q w / 2 ^ (256 + n) = 1 := by
    simp only [← sum_div, hq1, sum_const, card_univ, nsmul_eq_mul]
    simp [ZMod.card]
  have key2 : |(∑ s, ∑ w, q w / 2 ^ (256 + n) * ((#{y | output hN num y ∈ A s w} : ℝ) / 2 ^ 256))
      - (c : ℝ) / N| ≤ (c : ℝ) / 2 ^ 256 := by
    have e : (c : ℝ) / N = ∑ s : Bits (256 + n), ∑ w, q w / 2 ^ (256 + n) * (c / N) := by
      simp only [← sum_mul, hS, one_mul]
    rw [e]
    simp only [← sum_sub_distrib, ← mul_sub]
    calc _ ≤ ∑ s : Bits (256 + n), ∑ w, q w / 2 ^ (256 + n) * ((c : ℝ) / 2 ^ 256) := by
          refine (abs_sum_le_sum_abs _ _).trans (sum_le_sum fun s _ => ?_)
          refine (abs_sum_le_sum_abs _ _).trans (sum_le_sum fun w _ => ?_)
          rw [abs_mul, abs_of_nonneg (div_nonneg (hq w) (by positivity))]
          refine mul_le_mul_of_nonneg_left ?_ (div_nonneg (hq w) (by positivity))
          have := output_card hN num (A s w)
          rwa [hA s w] at this
      _ = _ := by simp only [← sum_mul, hS, one_mul]
  calc _ ≤ _ := abs_sub_le _ _ _
    _ ≤ _ := add_le_add key1 key2

/-- **推论（猜一个数）**：对手看到种子、系统随机数和所有被截获的数据以后猜一个数，
猜中的概率不超过 `1/N + 2⁻¹²⁹ + 2⁻²⁵⁶`。 -/
theorem guess_bound {W : Type*} [Fintype W]
    (pos : (Σ i, Fin (width i)) ≃ Fin n) (C : Finset ι)
    (p : (i : ι) → Bits (width i) → ℝ) (hp : ∀ i ∉ C, ∀ x, 0 ≤ p i x)
    (hp1 : ∀ i ∉ C, ∑ x, p i x = 1)
    (k : ι → ℝ) (hk : ∀ i ∉ C, ∀ x, p i x ≤ 2 ^ (-k i)) (h512 : 512 ≤ ∑ i ∈ Cᶜ, k i)
    (q : W → ℝ) (hq : ∀ w, 0 ≤ q w) (hq1 : ∑ w, q w = 1)
    (a : Bits (256 + n) → W → (i : ι) → Bits (width i)) (r : Bits (256 + n) → W → Bits 256)
    {N : ℕ} (hN : 0 < N) (num : Bits 256 ≃ Fin (2 ^ 256)) (guess : Bits (256 + n) → W → Fin N) :
    (∑ s, ∑ w, ∑ b, if output hN num (key pos C s (a s w) b (r s w)) = guess s w
        then q w * honestProb C p b / 2 ^ (256 + n) else 0)
      ≤ (1 : ℝ) / N + 2⁻¹ ^ 129 + 1 / 2 ^ 256 := by
  have h := steer_bound pos C p hp hp1 k hk h512 q hq hq1 a r hN num 1
    (fun s w => {guess s w}) (by simp)
  simp only [mem_singleton, Nat.cast_one] at h
  have := (abs_le.mp h).2
  linarith

/-- **定理二（系统随机数这道保险）**。全部传感器都被截获、被操控也没关系：`V` 是对手知道的一切，
哈希的结果 `z` 随便他定，只要最后异或的 `r` 是均匀的、和这些无关，
结果落进任意 `c` 个指定的值的概率和 `c / N` 差不到 `c · 2⁻²⁵⁶`。 -/
theorem steer_bound_of_system_random {V : Type*} [Fintype V]
    (q : V → ℝ) (hq : ∀ v, 0 ≤ q v) (hq1 : ∑ v, q v = 1) (z : V → Bits 256)
    {N : ℕ} (hN : 0 < N) (num : Bits 256 ≃ Fin (2 ^ 256)) (c : ℕ)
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
