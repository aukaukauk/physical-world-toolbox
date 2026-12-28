import Mathlib

/-!
# Toeplitz 哈希是 2-universal 的

输出第 `i` 位是 `⊕ⱼ s[i + j] · x[j]`。对任何非零的 `v`，种子均匀时 `T_s v` 也恰好均匀，
所以两个不同的输入撞上的概率恰好是 `2⁻ᵐ`。
-/

open Finset

namespace EntropyFusion

/-- `m` 位的比特串，加法就是异或。 -/
abbrev Bits (m : ℕ) := Fin m → ZMod 2

/-- Toeplitz 哈希：`n` 位输入 `x`，用 `m + n` 位种子 `s` 压成 `m` 位。 -/
def toeplitz {m n : ℕ} (s : Bits (m + n)) (x : Bits n) : Bits m :=
  fun i => ∑ j : Fin n, s ⟨i + j, by omega⟩ * x j

variable {m n : ℕ}

/-- 哈希对输入是线性的：各个源的贡献可以分开算、再异或起来。 -/
theorem toeplitz_add (s : Bits (m + n)) (x y : Bits n) :
    toeplitz s (x + y) = toeplitz s x + toeplitz s y := by
  funext i
  simp [toeplitz, mul_add, sum_add_distrib]

theorem toeplitz_sub (s : Bits (m + n)) (x y : Bits n) :
    toeplitz s (x - y) = toeplitz s x - toeplitz s y := by
  funext i
  simp [toeplitz, mul_sub, sum_sub_distrib]

/-- 固定输入时，哈希对种子也是线性的。 -/
def toeplitzHom (v : Bits n) : Bits (m + n) →+ Bits m where
  toFun s := toeplitz s v
  map_zero' := by funext i; simp [toeplitz]
  map_add' s t := by funext i; simp [toeplitz, add_mul, sum_add_distrib]

/-- 三角方程组总有解：从上往下，每一行都有一个只属于它的种子位。 -/
theorem exists_seed (v : Bits n) (J : Fin n) (hJ : v J = 1) (hmax : ∀ j, J < j → v j = 0)
    (y : ℕ → ZMod 2) (k : ℕ) :
    ∃ f : ℕ → ZMod 2, ∀ i < k, ∑ j : Fin n, f (i + j) * v j = y i := by
  induction k with
  | zero => exact ⟨0, by simp⟩
  | succ k ih =>
    obtain ⟨f, hf⟩ := ih
    refine ⟨Function.update f (k + J) (y k - ∑ j ∈ univ.erase J, f (k + j) * v j), ?_⟩
    intro i hi
    rcases Nat.lt_succ_iff_lt_or_eq.mp hi with h | rfl
    · rw [← hf i h]
      refine sum_congr rfl fun j _ => ?_
      by_cases hj : J < j
      · simp [hmax j hj]
      · have : (j : ℕ) ≤ J := by simpa using hj
        rw [Function.update_of_ne (by omega)]
    · rw [← add_sum_erase _ _ (mem_univ J)]
      have : ∑ j ∈ univ.erase J, Function.update f (i + J)
          (y i - ∑ j ∈ univ.erase J, f (i + j) * v j) (i + j) * v j
          = ∑ j ∈ univ.erase J, f (i + j) * v j := by
        refine sum_congr rfl fun j hj => ?_
        have hne : (j : ℕ) ≠ J := fun h => (ne_of_mem_erase hj) (Fin.ext h)
        rw [Function.update_of_ne (by omega)]
      rw [this]
      simp [hJ]

/-- `v ≠ 0` 时，每个输出都有种子能取到。 -/
theorem toeplitzHom_surjective {v : Bits n} (hv : v ≠ 0) :
    Function.Surjective (toeplitzHom (m := m) v) := by
  intro y
  obtain ⟨j₀, hj₀⟩ := Function.ne_iff.mp hv
  have hne : (univ.filter fun j => v j ≠ 0).Nonempty := ⟨j₀, by simpa using hj₀⟩
  set J := (univ.filter fun j => v j ≠ 0).max' hne with hJdef
  have hJ : v J ≠ 0 := by simpa using (max'_mem _ hne)
  have hJ1 : v J = 1 := by
    have : ∀ a : ZMod 2, a ≠ 0 → a = 1 := by decide
    exact this _ hJ
  have hmax : ∀ j, J < j → v j = 0 := by
    intro j hj
    by_contra h
    exact absurd (le_max' _ j (by simpa using h)) (not_le.mpr hj)
  obtain ⟨f, hf⟩ := exists_seed v J hJ1 hmax (fun i => if h : i < m then y ⟨i, h⟩ else 0) m
  refine ⟨fun t => f t, ?_⟩
  funext i
  have := hf i i.2
  simpa [toeplitzHom, toeplitz] using this

/-- **输出恰好均匀**：`v ≠ 0` 时，取到每个 `y` 的种子一样多，都是总数的 `2⁻ᵐ`。 -/
theorem card_toeplitz_eq {v : Bits n} (hv : v ≠ 0) (y : Bits m) :
    #{s : Bits (m + n) | toeplitz s v = y} * 2 ^ m = 2 ^ (m + n) := by
  have hs := toeplitzHom_surjective (m := m) hv
  have hfib : ∀ z : Bits m, #{s : Bits (m + n) | toeplitz s v = z}
      = #{s : Bits (m + n) | toeplitz s v = y} := fun z =>
    AddMonoidHom.card_fiber_eq_of_mem_range (toeplitzHom (m := m) v) (hs z) (hs y)
  have h := card_eq_sum_card_fiberwise (f := fun s : Bits (m + n) => toeplitz s v)
    (s := univ) (t := univ) (fun _ _ => by simp)
  simp only [hfib, sum_const, smul_eq_mul, card_univ] at h
  simp only [Fintype.card_fun, ZMod.card, Fintype.card_fin] at h
  rw [mul_comm]; exact h.symm

/-- **2-universal**：两个不同的输入，撞上的种子恰好占 `2⁻ᵐ`。 -/
theorem card_toeplitz_collision {x x' : Bits n} (h : x ≠ x') :
    #{s : Bits (m + n) | toeplitz s x = toeplitz s x'} * 2 ^ m = 2 ^ (m + n) := by
  rw [← card_toeplitz_eq (sub_ne_zero.mpr h) (0 : Bits m)]
  simp only [toeplitz_sub, sub_eq_zero]

end EntropyFusion
