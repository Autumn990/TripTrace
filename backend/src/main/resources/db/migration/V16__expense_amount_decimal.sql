-- Store expense amounts as exact decimal values. The NUMERIC conversion preserves historical amounts at cent precision; API writes are separately capped at 12 integer / 2 fraction digits.
ALTER TABLE trip_expense
    ALTER COLUMN amount TYPE NUMERIC USING round(amount::numeric, 2);

ALTER TABLE trip_expense
    ADD CONSTRAINT ck_trip_expense_amount_finite_nonnegative
    CHECK (amount >= 0 AND amount < 'Infinity'::numeric AND amount <> 'NaN'::numeric);
