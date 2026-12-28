import Mathlib

/-!
# 密钥换成结果：对 `n` 取余

密钥是 `0 .. M−1` 里均匀的一个数。对 `n` 取余后，每个结果的概率和 `1/n` 差不到 `1/M`。
-/

open Finset

namespace EntropyFusion

/-- 余数是 `r` 的密钥有 `⌊M/n⌋` 个或者再多一个。 -/
theorem card_mod_bounds (M n r : ℕ) (hr : r < n) :
    M / n ≤ #{k : Fin M | (k : ℕ) % n = r} ∧ #{k : Fin M | (k : ℕ) % n = r} ≤ M / n + 1 := by
  have h : #{k : Fin M | (k : ℕ) % n = r} = M.count (· ≡ r [MOD n]) := by
    rw [Nat.count_eq_card_filter_range, card_filter, card_filter,
      ← Fin.sum_univ_eq_sum_range (fun k => if k ≡ r [MOD n] then 1 else 0) M]
    simp only [Nat.ModEq, Nat.mod_eq_of_lt hr]
  rw [h, Nat.count_modEq_card M (by omega) r]
  split <;> omega

/-- 一个结果的概率和 `1/n` 差不到 `1/M`。 -/
theorem abs_mod_prob_sub_le (M n r : ℕ) (hM : 0 < M) (hr : r < n) :
    |(#{k : Fin M | (k : ℕ) % n = r} : ℝ) / M - 1 / n| ≤ 1 / M := by
  obtain ⟨h1, h2⟩ := card_mod_bounds M n r hr
  have hM' : (0 : ℝ) < M := by exact_mod_cast hM
  have hn' : (0 : ℝ) < n := by exact_mod_cast (by omega : 0 < n)
  have h1' : ((M / n : ℕ) : ℝ) ≤ #{k : Fin M | (k : ℕ) % n = r} := by exact_mod_cast h1
  have h2' : (#{k : Fin M | (k : ℕ) % n = r} : ℝ) ≤ (M / n : ℕ) + 1 := by exact_mod_cast h2
  have h3 : ((M / n : ℕ) : ℝ) ≤ M / n := Nat.cast_div_le
  have h4 : (M : ℝ) / n ≤ (M / n : ℕ) + 1 := (Nat.lt_floor_add_one _).le.trans (by
    rw [Nat.floor_div_eq_div])
  have e : (#{k : Fin M | (k : ℕ) % n = r} : ℝ) / M - 1 / n
      = (#{k : Fin M | (k : ℕ) % n = r} - (M : ℝ) / n) / M := by field_simp
  rw [e, abs_div, abs_of_pos hM']
  gcongr
  rw [abs_le]
  constructor <;> linarith

/-- 任何一组结果 `A`：落进去的概率和 `|A|/n` 差不到 `|A|/M`。 -/
theorem abs_mod_event_sub_le (M n : ℕ) (hM : 0 < M) (hn : 0 < n) (A : Finset (Fin n)) :
    |(#{k : Fin M | (⟨k % n, Nat.mod_lt _ hn⟩ : Fin n) ∈ A} : ℝ) / M - (#A : ℝ) / n| ≤ (#A : ℝ) / M := by
  have h : #{k : Fin M | (⟨k % n, Nat.mod_lt _ hn⟩ : Fin n) ∈ A}
      = ∑ r ∈ A, #{k : Fin M | (k : ℕ) % n = r} := by
    rw [card_eq_sum_card_fiberwise (f := fun k : Fin M => (⟨k % n, Nat.mod_lt _ hn⟩ : Fin n))
      (t := A) (fun k hk => by simpa using hk)]
    refine sum_congr rfl fun r hr => ?_
    congr 1
    ext k
    simp only [mem_filter, mem_univ, true_and, Fin.ext_iff]
    constructor
    · exact fun h => h.2
    · intro h
      exact ⟨by have : (⟨k % n, Nat.mod_lt _ hn⟩ : Fin n) = r := Fin.ext h
                rwa [this], h⟩
  have e : (#{k : Fin M | (⟨k % n, Nat.mod_lt _ hn⟩ : Fin n) ∈ A} : ℝ) / M - #A / n
      = ∑ r ∈ A, ((#{k : Fin M | (k : ℕ) % n = r} : ℝ) / M - 1 / n) := by
    rw [h, sum_sub_distrib, sum_const, nsmul_eq_mul, ← sum_div]
    push_cast
    ring
  rw [e]
  calc _ ≤ ∑ r ∈ A, |(#{k : Fin M | (k : ℕ) % n = r} : ℝ) / M - 1 / n| := abs_sum_le_sum_abs _ _
    _ ≤ ∑ _r ∈ A, 1 / (M : ℝ) := sum_le_sum fun r _ => abs_mod_prob_sub_le M n r hM r.2
    _ = #A / M := by rw [sum_const, nsmul_eq_mul]; ring

/-- 密钥的编码方式不影响结论：`num` 可以是任意一个双射。 -/
theorem abs_output_event_sub_le {Y : Type*} [Fintype Y] (M n : ℕ) (hM : 0 < M) (hn : 0 < n)
    (num : Y ≃ Fin M) (A : Finset (Fin n)) :
    |(#{y | (⟨num y % n, Nat.mod_lt _ hn⟩ : Fin n) ∈ A} : ℝ) / M - (#A : ℝ) / n|
      ≤ (#A : ℝ) / M := by
  have e : #{y | (⟨num y % n, Nat.mod_lt _ hn⟩ : Fin n) ∈ A}
      = #{k : Fin M | (⟨k % n, Nat.mod_lt _ hn⟩ : Fin n) ∈ A} :=
    card_equiv num (by simp)
  rw [e]
  exact abs_mod_event_sub_le M n hM hn A

end EntropyFusion
