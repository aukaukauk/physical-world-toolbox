import EntropyFusion.Toeplitz

/-!
# 和应用代码对数据

用定理里的 `toeplitz` 本身算一组输入，结果写死在这里；应用的 `ToeplitzHashTest` 算同一组，结果必须一样。
种子取公开种子的前 96 个字节，输入第 `k` 个字节是 `(37k + 11) mod 256`。每个字节高位在前。
-/

namespace EntropyFusion.Vector

/-- 从十六进制串里取第 `t` 位。 -/
def bit (hex : String) (t : ℕ) : ZMod 2 :=
  let c := (hex.toList.getD (t / 4) '0').toNat
  let v := if c ≥ 97 then c - 87 else c - 48
  if v.testBit (3 - t % 4) then 1 else 0

def seed : String :=
  "cace524be3bf4022419d0b0cb8bc1a8422d6059d04b0c7cdd79d1d263986f14e16dfa01953955a58f43994312f84937b" ++
  "edc80d8aca2b49d76bf410b30e1b7df4980069aa8dfa9ae7b598dc490c9838f7951c9a5b8afa3794b4a74a22e96f927b"

def input (t : ℕ) : ZMod 2 := if ((37 * (t / 8) + 11) % 256).testBit (7 - t % 8) then 1 else 0

/-- 256 位当成一个整数，第 0 位最高。 -/
def num (y : Bits 256) : ℕ := (List.ofFn y).foldl (fun a b => 2 * a + b.val) 0

def key : ℕ := num (toeplitz (m := 256) (n := 512) (fun t => bit seed t) (fun t => input t))

#guard key = 0x853d9ca031294c959f3dd3740c4ac592deb5b3ce80f6949b016e4defa703bad2
#guard key % 100 = 14
#guard key % 2000000001 = 711352622

end EntropyFusion.Vector
