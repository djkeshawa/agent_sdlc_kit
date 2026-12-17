# Make stock reservations replayable

An import can contain retries, delayed requests and competing orders. Repair the existing public replay API. Each call is one isolated history. Neither argument may change, even when a request fails.

Stock contains 1 to 32 entries, each 0 to 1,000,000. Entries are indexed from zero. The second argument contains 0 to 512 events in nondecreasing time, processed in array order even at equal times. Inputs satisfy the following grammar, with one ASCII space between tokens and unsigned decimal integers without leading zeros. No other inputs need handling. Time t is 0 to 9,007,199,254,740,991. IDs are case-sensitive ASCII letters and digits, length 1 to 20.

* `t H id ttl sku qty [sku qty ...]` attempts a hold. TTL is 1 to 1,000,000. There are 1 to 32 pairs of an existing SKU and a quantity of 1 to 1,000,000. Sum duplicate SKUs. If all are available, reserve the whole basket and return HELD. Otherwise reserve nothing and remember REJECTED.
* For any previously seen hold ID, compare the TTL and aggregated basket. Ignore time, pair order and grouping. If they differ, return CONFLICT with no change. Otherwise report that ID's current state. A retry never restarts a clock or reserves again, even after rejection, expiry, cancellation or purchase.
* `t C id` confirms a live hold, changing it to SOLD. Its stock is permanently consumed. `t R id` releases a live hold, restoring the basket and changing it to RELEASED. Either command on a terminal ID returns its state unchanged. On an unknown ID report MISSING, without using up the ID.
* `t Q` reports STOCK.
* Immediately before every event expire all live holds whose elapsed time since their first successful reservation is at least their TTL. Return their stock and remember EXPIRED. The mathematical deadline may exceed the largest allowed input time.

Return one string per event. Each is its status, a literal vertical bar and the free stock **after** processing in SKU order, joined by commas, with no spaces.
For [2, 1] and ["1 H a 2 0 2 1 1","2 C b","3 C a","3 H a 2 1 1 0 2"], return ["HELD|0,0","MISSING|0,0","EXPIRED|2,1","EXPIRED|2,1"].
