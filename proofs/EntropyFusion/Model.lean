import EntropyFusion.Toeplitz
import EntropyFusion.LeftoverHash
import EntropyFusion.Output

/-!
# 对手模型：种子公开、对手边看边选

- `ι` 是全部数据块。每块来自一个传感器，长度 `width i` 固定，在输入里的位置由 `pos` 定死。
- `P v x`：对手的其他信息是 `v`、全部数据是 `x` 的概率。各块之间、数据和 `v` 之间都**可以相关**。
- `ℓ v x`：采集过程泄露出去的东西，例如每块的健康检测过没过。可以是数据的任意函数。
- 种子 `s` 是公开的，对手看着它制定策略。唯一的要求是 `P` 和 `ℓ` 不随种子变。
-/

open Finset

namespace EntropyFusion

variable {ι : Type*} [Fintype ι] [DecidableEq ι] {width : ι → ℕ} {n N : ℕ}

theorem card_bits (m : ℕ) : (Fintype.card (Bits m) : ℝ) = 2 ^ m := by simp [ZMod.card]

/-- 全部数据块。 -/
abbrev Data (width : ι → ℕ) := (i : ι) → Bits (width i)

/-- 按固定位置拼成哈希的输入。 -/
def place (pos : (Σ i, Fin (width i)) ≃ Fin n) (x : Data width) : Bits n :=
  fun t => x (pos.symm t).1 (pos.symm t).2

omit [Fintype ι] [DecidableEq ι] in
theorem place_add (pos : (Σ i, Fin (width i)) ≃ Fin n) (x y : Data width) :
    place pos (x + y) = place pos x + place pos y := rfl

omit [Fintype ι] [DecidableEq ι] in
/-- 数据不同，拼出来的输入就不同。 -/
theorem place_injective (pos : (Σ i, Fin (width i)) ≃ Fin n) :
    Function.Injective (place pos) := by
  have read : ∀ (x : Data width) (q : Σ i, Fin (width i)), place pos x (pos q) = x q.1 q.2 := by
    intro x q
    unfold place
    rw [pos.symm_apply_apply]
  intro x y h
  funext i j
  rw [← read x ⟨i, j⟩, h, read y ⟨i, j⟩]

/-! ## 对手 -/

/-- 对手（连同采集流程）在一次生成里做的全部决定。 -/
structure Action (width : ι → ℕ) (N : ℕ) where
  /-- 截获并控制了哪些块。 -/
  captured : Finset ι
  /-- 哪些块最后进了哈希；没采满、没通过检测的块按全零算。 -/
  used : Finset ι
  /-- 被控制的块填什么。 -/
  fill : Data width
  /-- 最后异或进去的系统随机数，这里也归对手定。 -/
  shift : Bits 256
  /-- 想让结果落进哪些值。 -/
  target : Finset (Fin N)

/-- 实际进入哈希的数据。 -/
def Action.mix (a : Action width N) (x : Data width) : Data width :=
  fun j => if j ∈ a.used then (if j ∈ a.captured then a.fill j else x j) else 0

/-- 对手的策略：可以边看边决定下一个截获谁，但只能依据公开信息、泄露的信息和已经截获的数据。
`seen` 说的就是这件事：被截获的数据一样，他的决定就一样。 -/
structure Attack (V L : Type*) (width : ι → ℕ) (N : ℕ) where
  act : V → L → Data width → Action width N
  seen : ∀ v l x x', (∀ i ∈ (act v l x).captured, x i = x' i) → act v l x' = act v l x

/-- `G` 里进了哈希、又没被截获的块。 -/
def Action.alive (G : Finset ι) (a : Action width N) : Finset ι :=
  {i ∈ G | i ∈ a.used ∧ i ∉ a.captured}

omit [Fintype ι] in
/-- **两块规则**：至少两块可信的数据进了哈希，而对手至多拿下其中一块，就一定还剩一块。 -/
theorem alive_of_two (G : Finset ι) (a : Action width N) (h2 : 2 ≤ #(G ∩ a.used))
    (h1 : #(G ∩ a.captured) ≤ 1) : (a.alive G).Nonempty := by
  by_contra h
  rw [not_nonempty_iff_eq_empty] at h
  have : G ∩ a.used ⊆ G ∩ a.captured := by
    intro i hi
    simp only [mem_inter] at hi ⊢
    refine ⟨hi.1, ?_⟩
    by_contra hc
    have : i ∈ a.alive G := by simp [Action.alive, hi.1, hi.2, hc]
    simp [h] at this
  have := card_le_card this
  omega

open Classical in
/-- 从剩下的块里挑一块。 -/
noncomputable def survivor (G : Finset ι) (a : Action width N) : Option ι :=
  if h : (a.alive G).Nonempty then some h.choose else none

omit [Fintype ι] in
theorem survivor_spec {G : Finset ι} {a : Action width N} {i : ι} (h : survivor G a = some i) :
    i ∈ G ∧ i ∈ a.used ∧ i ∉ a.captured := by
  unfold survivor at h
  split at h
  · rename_i hn
    have := hn.choose_spec
    rw [Option.some.inj h] at this
    simpa [Action.alive] using this
  · simp at h

omit [Fintype ι] in
open Classical in
theorem alive_eq_sum (G : Finset ι) (a : Action width N) (r : ℝ) :
    (if (a.alive G).Nonempty then r else 0) = ∑ i ∈ G, if survivor G a = some i then r else 0 := by
  by_cases h : (a.alive G).Nonempty
  · have e : survivor G a = some h.choose := by simp [survivor, h]
    have hG := (survivor_spec e).1
    simp [h, e, hG]
  · have e : survivor G a = none := by simp [survivor, h]
    simp [h, e]

/-! ## 只看一块 -/

/-- 只含第 `i` 块时的哈希。 -/
def blockHash (pos : (Σ i, Fin (width i)) ≃ Fin n) (i : ι) (s : Bits (256 + n))
    (b : Bits (width i)) : Bits 256 :=
  toeplitz s (place pos (Pi.single i b))

variable {V L : Type*} [Fintype V] [Fintype L] [DecidableEq L]

/-- 除第 `i` 块以外全部公开时的联合分布。看到的是 `(v, 泄露, 第 i 块置零的数据)`。 -/
def viewed (P : V → Data width → ℝ) (ℓ : V → Data width → L) (i : ι) :
    V × L × Data width → Bits (width i) → ℝ :=
  fun w b => if w.2.2 i = 0 ∧ ℓ w.1 (Function.update w.2.2 i b) = w.2.1
    then P w.1 (Function.update w.2.2 i b) else 0

/-- **第 `i` 块的熵**：看到 `v` 和其他所有块以后，一次猜中第 `i` 块的概率。 -/
noncomputable def guessProb (P : V → Data width → ℝ) (i : ι) : ℝ :=
  ∑ v, ∑ z : Data width, if z i = 0
    then univ.sup' univ_nonempty (fun b => P v (Function.update z i b)) else 0

theorem sum_update (i : ι) (F : Data width → ℝ) :
    ∑ x, F x = ∑ z : Data width, ∑ b, if z i = 0 then F (Function.update z i b) else 0 := by
  rw [← Fintype.sum_prod_type' (f := fun (z : Data width) (b : Bits (width i)) =>
    if z i = 0 then F (Function.update z i b) else 0), ← sum_filter]
  symm
  refine sum_bij' (fun q _ => Function.update q.1 i q.2)
    (fun x _ => (Function.update x i 0, x i)) ?_ ?_ ?_ ?_ ?_
  · simp
  · simp
  · rintro ⟨z, b⟩ hq
    have hz : z i = 0 := by simpa using hq
    simp [← hz]
  · simp
  · simp

theorem sum_viewed (ℓ : V → Data width → L) (i : ι) (f : V → L → Data width → ℝ) :
    ∑ v, ∑ x, f v (ℓ v x) x = ∑ w : V × L × Data width, ∑ b,
      if w.2.2 i = 0 ∧ ℓ w.1 (Function.update w.2.2 i b) = w.2.1
        then f w.1 w.2.1 (Function.update w.2.2 i b) else 0 := by
  simp only [Fintype.sum_prod_type]
  refine sum_congr rfl fun v _ => ?_
  rw [sum_update i, sum_comm (s := (univ : Finset L))]
  refine sum_congr rfl fun z _ => ?_
  rw [sum_comm (s := (univ : Finset L))]
  refine sum_congr rfl fun b _ => ?_
  by_cases hz : z i = 0 <;> simp [hz]

omit [Fintype ι] [Fintype V] [Fintype L] in
theorem viewed_nonneg {P : V → Data width → ℝ} (hP : ∀ v x, 0 ≤ P v x) (ℓ : V → Data width → L)
    (i : ι) (w b) : 0 ≤ viewed P ℓ i w b := by
  unfold viewed
  split
  · exact hP _ _
  · exact le_rfl

/-- 这个种子有多差：各块哈希值偏离均匀的总量。和对手的策略无关。 -/
noncomputable def seedError (pos : (Σ i, Fin (width i)) ≃ Fin n) (P : V → Data width → ℝ)
    (ℓ : V → Data width → L) (G : Finset ι) (s : Bits (256 + n)) : ℝ :=
  (∑ i ∈ G, ∑ w, ∑ y, |hashed (blockHash pos i) (viewed P ℓ i) s w y
    - (∑ b, viewed P ℓ i w b) / 2 ^ 256|) / 2

/-! ## 结果 -/

/-- 把 256 位密钥读成一个整数再对 `N` 取余，得到最终结果。 -/
def output (hN : 0 < N) (num : Bits 256 ≃ Fin (2 ^ 256)) (y : Bits 256) : Fin N :=
  ⟨num y % N, Nat.mod_lt _ hN⟩

theorem output_card (hN : 0 < N) (num : Bits 256 ≃ Fin (2 ^ 256)) (A : Finset (Fin N)) :
    |(#{y | output hN num y ∈ A} : ℝ) / 2 ^ 256 - (#A : ℝ) / N| ≤ (#A : ℝ) / 2 ^ 256 := by
  have h := abs_output_event_sub_le (2 ^ 256) N (Nat.two_pow_pos 256) hN num A
  rw [Nat.cast_pow, Nat.cast_ofNat] at h
  exact h

/-- 最终结果 = (Toeplitz(种子, 数据) ⊕ 系统随机数) mod N。 -/
def result (hN : 0 < N) (num : Bits 256 ≃ Fin (2 ^ 256)) (pos : (Σ i, Fin (width i)) ≃ Fin n)
    (s : Bits (256 + n)) (a : Action width N) (x : Data width) : Fin N :=
  output hN num (toeplitz s (place pos (a.mix x)) + a.shift)

open Classical in
/-- 还剩可信的块、而且结果落进对手指定的值的概率。 -/
noncomputable def winProb (hN : 0 < N) (num : Bits 256 ≃ Fin (2 ^ 256))
    (pos : (Σ i, Fin (width i)) ≃ Fin n) (P : V → Data width → ℝ) (ℓ : V → Data width → L)
    (G : Finset ι) (s : Bits (256 + n)) (T : Attack V L width N) : ℝ :=
  ∑ v, ∑ x, if ((T.act v (ℓ v x) x).alive G).Nonempty then
    (if result hN num pos s (T.act v (ℓ v x) x) x ∈ (T.act v (ℓ v x) x).target
      then P v x else 0) else 0

open Classical in
/-- 还剩可信的块的概率。 -/
noncomputable def safeProb (P : V → Data width → ℝ) (ℓ : V → Data width → L)
    (G : Finset ι) (T : Attack V L width N) : ℝ :=
  ∑ v, ∑ x, if ((T.act v (ℓ v x) x).alive G).Nonempty then P v x else 0

end EntropyFusion
