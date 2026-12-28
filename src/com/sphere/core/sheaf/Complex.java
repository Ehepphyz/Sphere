package com.sphere.core.sheaf;

/** A complex number, as a column gives one out and takes one in. */
public record Complex(double re, double im) {

    public double abs() {
        return Math.hypot(re, im);
    }

    @Override
    public String toString() {
        final String i = Numerals.text(Math.abs(im));
        final String sign = im < 0 || (im == 0 && 1 / im < 0) ? "-" : "+";
        return re == 0 && 1 / re > 0 ? ("-".equals(sign) ? "-" : "") + i + "j" : Numerals.text(re) + sign + i + "j";
    }
}
