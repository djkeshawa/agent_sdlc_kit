package com.example.tally;

import java.util.ArrayList;
import java.util.List;

/** Numbers that were added, in the order they came. */
public final class Tally {
    private final List<Integer> numbers = new ArrayList<>();

    public void add(int number) {
        numbers.add(number);
    }

    public int count() {
        return numbers.size();
    }

    public int sum() {
        int sum = 0;
        for (int n : numbers) {
            sum += n;
        }
        return sum;
    }

    public int largest() {
        int largest = Integer.MIN_VALUE;
        for (int n : numbers) {
            largest = Math.max(largest, n);
        }
        return largest;
    }

    public boolean isEmpty() {
        return numbers.isEmpty();
    }
}
