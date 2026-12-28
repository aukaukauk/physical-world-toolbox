import EntropyFusion.Model

/-!
# 种子定了以后，任何策略能占多少便宜
-/

open Finset

namespace EntropyFusion

variable {ι : Type*} [Fintype ι] [DecidableEq ι] {width : ι → ℕ} {n N : ℕ}
variable {V L : Type*} [Fintype V] [Fintype L] [DecidableEq L]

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

/-- 按哈希值分组求和。 -/
theorem sum_regroup {X Y : Type*} [Fintype X] [Fintype Y] [DecidableEq Y] (h : X → Y)
    (E : Y → Prop) [DecidablePred E] (q : X → ℝ) :
    ∑ b, (if E (h b) then q b else 0)
      = ∑ y, if E y then (∑ b, if h b = y then q b else 0) else 0 := by
  have : ∀ y, (if E y then (∑ b, if h b = y then q b else 0) else 0)
      = ∑ b, if h b = y then (if E y then q b else 0) else 0 := by
    intro y
    split <;> simp
  simp only [this]
  rw [sum_comm]
  simp

open Classical in
theorem sum_alive (G : Finset ι) (F : V → Data width → Action width N)
    (r : V → Data width → ℝ) :
    ∑ v, ∑ x, (if ((F v x).alive G).Nonempty then r v x else 0)
      = ∑ i ∈ G, ∑ v, ∑ x, if survivor G (F v x) = some i then r v x else 0 := by
  rw [sum_comm (s := G)]
  refine sum_congr rfl fun v _ => ?_
  rw [sum_comm (s := G)]
  exact sum_congr rfl fun x _ => alive_eq_sum G _ _

omit [Fintype ι] in
theorem mix_update {a : Action width N} {i : ι} (hu : i ∈ a.used) (hc : i ∉ a.captured)
    {z : Data width} (hz : z i = 0) (b : Bits (width i)) :
    a.mix (Function.update z i b) = Pi.single i b + a.mix z := by
  funext j
  by_cases h : j = i
  · subst h
    simp [Action.mix, hu, hc, hz]
  · simp [Action.mix, h]

/-- 固定一个种子，任何策略占到的便宜都不超过这个种子的 `seedError`。 -/
theorem abs_win_sub_le (hN : 0 < N) (num : Bits 256 ≃ Fin (2 ^ 256))
    (pos : (Σ i, Fin (width i)) ≃ Fin n) {P : V → Data width → ℝ}
    (hP : ∀ v x, 0 ≤ P v x) (hP1 : ∑ v, ∑ x, P v x = 1) (ℓ : V → Data width → L)
    (G : Finset ι) (s : Bits (256 + n)) (T : Attack V L width N) (c : ℕ)
    (hc : ∀ v l x, #(T.act v l x).target = c) :
    |winProb hN num pos P ℓ G s T - safeProb P ℓ G T * ((c : ℝ) / N)|
      ≤ seedError pos P ℓ G s + (c : ℝ) / 2 ^ 256 := by
  classical
  have cY : (Fintype.card (Bits 256) : ℝ) = 2 ^ 256 := card_bits _
  -- 第 i 块存活的概率
  set mass : ι → ℝ := fun i => ∑ v, ∑ x,
    if survivor G (T.act v (ℓ v x) x) = some i then P v x else 0 with hmass
  set win : ι → ℝ := fun i => ∑ v, ∑ x,
    if survivor G (T.act v (ℓ v x) x) = some i then
      (if result hN num pos s (T.act v (ℓ v x) x) x ∈ (T.act v (ℓ v x) x).target
        then P v x else 0) else 0 with hwin
  have hW : winProb hN num pos P ℓ G s T = ∑ i ∈ G, win i :=
    sum_alive G (fun v x => T.act v (ℓ v x) x) _
  have hS : safeProb P ℓ G T = ∑ i ∈ G, mass i :=
    sum_alive G (fun v x => T.act v (ℓ v x) x) _
  have hS1 : safeProb P ℓ G T ≤ 1 := by
    rw [← hP1]
    refine sum_le_sum fun v _ => sum_le_sum fun x _ => ?_
    split
    · exact le_rfl
    · exact hP v x
  -- 存活的块不影响对手的决定
  have hact : ∀ v l (z : Data width) i b, z i = 0 →
      (survivor G (T.act v l (Function.update z i b)) = some i ↔ survivor G (T.act v l z) = some i)
      ∧ (survivor G (T.act v l z) = some i →
          T.act v l (Function.update z i b) = T.act v l z) := by
    intro v l z i b _
    have fwd : ∀ x x' : Data width, (∀ j, j ≠ i → x j = x' j) →
        survivor G (T.act v l x) = some i → T.act v l x' = T.act v l x := by
      intro x x' hxx h
      refine T.seen v l x x' fun j hj => hxx j ?_
      rintro rfl
      exact (survivor_spec h).2.2 hj
    have h1 : ∀ j, j ≠ i → Function.update z i b j = z j := fun j hj => Function.update_of_ne hj _ _
    refine ⟨⟨fun h => ?_, fun h => ?_⟩, fun h => fwd z _ (fun j hj => (h1 j hj).symm) h⟩
    · rw [fwd _ z h1 h]; exact h
    · rw [fwd z _ (fun j hj => (h1 j hj).symm) h]; exact h
  have key : ∀ i ∈ G, |win i - mass i * ((c : ℝ) / N)|
      ≤ (∑ w, ∑ y, |hashed (blockHash pos i) (viewed P ℓ i) s w y
          - (∑ b, viewed P ℓ i w b) / 2 ^ 256|) / 2 + mass i * ((c : ℝ) / 2 ^ 256) := by
    intro i _
    set A : V × L × Data width → Action width N := fun w => T.act w.1 w.2.1 w.2.2 with hA
    set off : V × L × Data width → Bits 256 := fun w =>
      toeplitz s (place pos ((A w).mix w.2.2)) + (A w).shift with hoff
    set Q : V × L × Data width → ℝ := fun w => ∑ b, viewed P ℓ i w b with hQ
    have hQ0 : ∀ w, 0 ≤ Q w := fun w => sum_nonneg fun b _ => viewed_nonneg hP ℓ i w b
    -- 决定只看别的块，可以提到求和外面
    have pull : ∀ (w : V × L × Data width) (φ : Bits (width i) → ℝ),
        (∑ b, if w.2.2 i = 0 ∧ ℓ w.1 (Function.update w.2.2 i b) = w.2.1 then
          (if survivor G (T.act w.1 w.2.1 (Function.update w.2.2 i b)) = some i then φ b else 0)
          else 0)
        = if survivor G (A w) = some i then
          ∑ b, (if w.2.2 i = 0 ∧ ℓ w.1 (Function.update w.2.2 i b) = w.2.1 then φ b else 0)
          else 0 := by
      intro w φ
      by_cases hz : w.2.2 i = 0
      · simp only [(hact w.1 w.2.1 w.2.2 i _ hz).1]
        by_cases h : survivor G (T.act w.1 w.2.1 w.2.2) = some i <;> simp [hA, h]
      · simp [hz]
    have m1 : mass i = ∑ w, if survivor G (A w) = some i then Q w else 0 := by
      rw [hmass]
      refine (sum_viewed ℓ i
        (fun v l x => if survivor G (T.act v l x) = some i then P v x else 0)).trans ?_
      exact sum_congr rfl fun w _ => pull w _
    have w1 : win i = ∑ w, if survivor G (A w) = some i then
        ∑ y, (if output hN num (y + off w) ∈ (A w).target
          then hashed (blockHash pos i) (viewed P ℓ i) s w y else 0) else 0 := by
      rw [hwin]
      refine (sum_viewed ℓ i (fun v l x => if survivor G (T.act v l x) = some i then
        (if result hN num pos s (T.act v l x) x ∈ (T.act v l x).target then P v x else 0)
        else 0)).trans ?_
      refine sum_congr rfl fun w _ => (pull w _).trans ?_
      by_cases h : survivor G (A w) = some i
      · rw [if_pos h, if_pos h]
        refine Eq.trans ?_ (sum_regroup (blockHash pos i s)
          (fun y => output hN num (y + off w) ∈ (A w).target) (viewed P ℓ i w))
        refine sum_congr rfl fun b _ => ?_
        by_cases hz : w.2.2 i = 0
        · have ha : T.act w.1 w.2.1 (Function.update w.2.2 i b) = A w :=
            (hact w.1 w.2.1 w.2.2 i b hz).2 h
          have hsp := survivor_spec h
          have hr : result hN num pos s (A w) (Function.update w.2.2 i b)
              = output hN num (blockHash pos i s b + off w) := by
            simp only [result, blockHash, hoff]
            rw [mix_update hsp.2.1 hsp.2.2 hz, place_add, toeplitz_add, add_assoc]
          rw [ha, hr]
          unfold viewed
          split <;> split <;> rfl
        · simp [viewed, hz]
      · rw [if_neg h, if_neg h]
    rw [m1, w1, sum_mul, ← sum_sub_distrib, sum_mul, sum_div, ← sum_add_distrib]
    refine (abs_sum_le_sum_abs _ _).trans (sum_le_sum fun w _ => ?_)
    by_cases h : survivor G (A w) = some i
    · simp only [if_pos h]
      set H := hashed (blockHash pos i) (viewed P ℓ i) s w with hH
      have hd : ∑ y, (H y - Q w / 2 ^ 256) = 0 := by
        rw [sum_sub_distrib, hH, hashed_sum, sum_const, card_univ, nsmul_eq_mul, cY,
          mul_div_cancel₀ _ (by positivity), sub_self]
      have hE : #{y | output hN num (y + off w) ∈ (A w).target}
          = #{y | output hN num y ∈ (A w).target} :=
        card_equiv (Equiv.addRight (off w)) (by simp)
      have hsplit : ∑ y, (if output hN num (y + off w) ∈ (A w).target then H y else 0)
          - Q w * ((c : ℝ) / N)
          = ∑ y, (if output hN num (y + off w) ∈ (A w).target then H y - Q w / 2 ^ 256 else 0)
            + Q w * ((#{y | output hN num y ∈ (A w).target} : ℝ) / 2 ^ 256 - (c : ℝ) / N) := by
        have e : ∀ y, (if output hN num (y + off w) ∈ (A w).target
              then H y - Q w / 2 ^ 256 else 0)
            = (if output hN num (y + off w) ∈ (A w).target then H y else 0)
              - (if output hN num (y + off w) ∈ (A w).target then Q w / 2 ^ 256 else 0) := by
          intro y
          split <;> simp
        simp only [e, sum_sub_distrib]
        rw [← sum_filter (p := fun y => output hN num (y + off w) ∈ (A w).target)
          (f := fun _ => Q w / 2 ^ 256), sum_const, nsmul_eq_mul, hE]
        ring
      rw [hsplit]
      refine (abs_add_le _ _).trans (add_le_add (abs_sum_ite_le _ hd _) ?_)
      rw [abs_mul, abs_of_nonneg (hQ0 w)]
      refine mul_le_mul_of_nonneg_left ?_ (hQ0 w)
      have := output_card hN num (A w).target
      rwa [show #(A w).target = c from hc _ _ _] at this
    · simp only [if_neg h, zero_mul, sub_zero, abs_zero, add_zero]
      exact div_nonneg (sum_nonneg fun _ _ => abs_nonneg _) two_pos.le
  rw [hW, hS, sum_mul, ← sum_sub_distrib]
  calc _ ≤ ∑ i ∈ G, |win i - mass i * ((c : ℝ) / N)| := abs_sum_le_sum_abs _ _
    _ ≤ _ := sum_le_sum key
    _ = seedError pos P ℓ G s + (∑ i ∈ G, mass i) * ((c : ℝ) / 2 ^ 256) := by
        rw [sum_add_distrib, ← sum_div, ← sum_mul, seedError]
    _ ≤ _ := by
        rw [← hS]
        exact add_le_add le_rfl (mul_le_of_le_one_left (div_nonneg (Nat.cast_nonneg c) (pow_nonneg two_pos.le _)) hS1)

end EntropyFusion
