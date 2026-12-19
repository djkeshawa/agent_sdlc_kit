# Recover text records from binary chunks

Replace the public decoder's line-based prototype. Each call receives a complete capture as an array of arbitrary byte chunks. Chunks, including empty chunks, are transport boundaries only. Do not change any input. Captures contain 0 to 512 chunks and at most 65,536 bytes total. Inputs always meet these bounds, and the array and its elements are never null. Captures are independent.

Scan from left to right, skipping noise until the ASCII byte @. Emit one string per frame or damaged candidate in order. The exact wire format is `@length:payload,`. Length is an ASCII byte count from 0 to 1024, in ordinary decimal with no leading zeros except the number 0. There is no escaping. Byte values are unsigned, 0 to 255, even in a Java byte array. The following state transitions define recovery.

* Once @ starts a header, process each byte immediately. A colon ends a nonempty length. On a second digit after an initial 0, a digit making the value exceed 1024, or any other header byte, emit HEADER. Consume the offending byte unless it is @, which starts the next candidate immediately. Ignore noise again. A colon before the first digit is an error.
* After the colon, consume exactly that many raw bytes, including markers, commas, line breaks and NUL. The next byte must be a comma. For any other byte emit TRAILER, consuming that byte unless it starts the next candidate with @. A trailer error wins even if the payload was not valid UTF-8.
* With a proper trailer, decode the payload as strict UTF-8. Emit UTF8 for malformed sequences including overlong, truncated, surrogate and out-of-range encodings. Otherwise emit OK: followed by the exact Unicode text, preserving U+FEFF even at the beginning. Do not normalize or replace errors.
* At end of capture, emit SHORT once if a candidate is still waiting for any header byte, payload byte or trailer. Ignore trailing noise outside a candidate.

For ASCII chunks ["x@3:a","@b,@0:","@1:x,@"], return ["OK:a@b","TRAILER","OK:x","SHORT"]. A single @ at end is incomplete. A candidate already rejected as HEADER cannot also produce SHORT.
