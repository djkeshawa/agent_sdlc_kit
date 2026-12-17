"""Small additional acceptance packs. Fixed before reading the first submissions."""
from controls import vectors

# One interaction per pack. These hand-calculated results do not use a solution.
PACKS = {
    "leases": [
        ([[2, 0], ["0 H x 2 0 1 1 1", "0 H y 1 0 2", "1 H x 2 0 1 1 1"]],
         ["REJECTED|2,0", "HELD|0,0", "REJECTED|2,0"]),
        ([[3], ["1 H X 3 0 2 0 1", "2 H X 3 0 3", "2 H X 4 0 3", "4 C X", "4 R X"]],
         ["HELD|0", "HELD|0", "CONFLICT|0", "EXPIRED|3", "EXPIRED|3"]),
        ([[3], ["1 H Z 1 0 2", "1 C Z", "2 R Z", "2 H Z 1 0 2", "3 Q"]],
         ["HELD|1", "SOLD|1", "SOLD|1", "SOLD|1", "STOCK|1"]),
    ],
    "dispatch": [
        ([[[2, 3, -1], [2, -1, 2], [2, -1, -1]]], [1, 2, 0]),
        ([[[9007199254740991, 9007199254740990], [9007199254740991, 9007199254740991]]], [1, 0]),
        ([[[3, 4], [3, 4], [3, 4], [-1, -1]]], [0, 1, -1, -1]),
    ],
    "frames": [
        ([[list(b"x@3:\xe2"), [], list(b"\x82\xac,@0:,")]], ["OK:\u20ac", "OK:"]),
        ([[list(b"@1:\xc0@3:\xef\xbb\xbf,@2:")]], ["TRAILER", "OK:\ufeff", "SHORT"]),
        ([[list(b"@00:,@@3:a@b,@4:\xf4\x90\x80\x80,")]], ["HEADER", "HEADER", "OK:a@b", "UTF8"]),
    ],
}


def reviewer(task, lang):
    name = "OwnerTest.java" if lang == "java" else "owner.test.cjs"
    return name, vectors(task, lang, PACKS[task], "OwnerTest")


if __name__ == "__main__":
    from reference import answer
    for k, samples in PACKS.items():
        for args, expected in samples:
            assert answer(k, args) == expected, (k, args, expected)
    print("Nine worked interactions agree with the oracle")
