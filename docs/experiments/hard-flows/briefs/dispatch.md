# Dispatch jobs across an incomplete cost matrix

An earlier allocator picks the nearest available worker. It leaves feasible jobs behind and can overcharge. Repair the existing public assignment API.

A rectangular array has one row per job and one column per worker. Each dimension is at most 48. Zero rows and zero columns are valid. A cost of -1 forbids an edge. Every other cost is an integer from 0 through 9,007,199,254,740,991 inclusive. Reject a null matrix, a null row, unequal row lengths, too many rows or columns, and any cost outside this domain. JavaScript arguments are ordinary dense arrays and costs are numbers. Also reject nonarrays, non-numbers, nonfinite and fractional costs. Never mutate inputs, even during validation.

Return one integer per job, in row order. Use the zero-based index of its assigned worker or -1 for an unassigned job. Each worker can serve at most one job. Optimize these objectives in strict order.

1. Assign as many jobs as possible using only allowed edges.
2. Minimize the **exact** sum of assigned costs. An aggregate may exceed the range of exact JavaScript numbers.
3. Among the remaining ties, choose the lexicographically smallest vector. Compare from job zero. Every worker index precedes unassigned, so -1 ranks last for this comparison only.

For [[1,2],[1,-1]] return [1,0]. For [[4],[4]] return [0,-1]. For [[],[]] return [-1,-1]. For [] return []. This runs on a request path. Use a polynomial-time algorithm. A batch may contain dense or sparse 48 by 48 matrices. No external solver is available.
