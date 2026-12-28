package com.sphere.core.hepstats;

/**
 * The small dense linear algebra Hepstats needs (covariance matrices, normal equations, the inverse of a Hessian),
 * written out so that Java, C++, Python and Julia do the same operations in the same order.
 */
public final class Linalg {

    private Linalg() {
        throw new UnsupportedOperationException("Utility class cannot be instantiated.");
    }

    public static double[][] copy(double[][] a) {
        final double[][] c = new double[a.length][];
        for (int i = 0; i < a.length; i++) c[i] = a[i].clone();
        return c;
    }

    public static double[][] identity(int n) {
        final double[][] m = new double[n][n];
        for (int i = 0; i < n; i++) m[i][i] = 1;
        return m;
    }

    public static double[][] diagonal(double[] d) {
        final double[][] m = new double[d.length][d.length];
        for (int i = 0; i < d.length; i++) m[i][i] = d[i];
        return m;
    }

    public static double[][] transpose(double[][] a) {
        if (a.length == 0) return new double[0][0];
        final double[][] t = new double[a[0].length][a.length];
        for (int i = 0; i < a.length; i++) for (int j = 0; j < a[0].length; j++) t[j][i] = a[i][j];
        return t;
    }

    public static double[][] multiply(double[][] a, double[][] b) {
        final int n = a.length;
        final int m = b.length == 0 ? 0 : b[0].length;
        final int k = b.length;
        final double[][] c = new double[n][m];
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < m; j++) {
                double s = 0;
                for (int l = 0; l < k; l++) s += a[i][l] * b[l][j];
                c[i][j] = s;
            }
        }
        return c;
    }

    public static double[] multiply(double[][] a, double[] x) {
        final double[] y = new double[a.length];
        for (int i = 0; i < a.length; i++) {
            double s = 0;
            for (int j = 0; j < x.length; j++) s += a[i][j] * x[j];
            y[i] = s;
        }
        return y;
    }

    public static double dot(double[] a, double[] b) {
        double s = 0;
        for (int i = 0; i < a.length; i++) s += a[i] * b[i];
        return s;
    }

    /** x^T A x. */
    public static double quadratic(double[][] a, double[] x) {
        double s = 0;
        for (int i = 0; i < x.length; i++) {
            double r = 0;
            for (int j = 0; j < x.length; j++) r += a[i][j] * x[j];
            s += x[i] * r;
        }
        return s;
    }

    /** J C J^T: a covariance carried by a linear map. */
    public static double[][] sandwich(double[][] j, double[][] c) {
        return multiply(multiply(j, c), transpose(j));
    }

    /** The lower triangle L of C = L L^T, or null when C is not positive definite. */
    public static double[][] cholesky(double[][] c) {
        final int n = c.length;
        final double[][] l = new double[n][n];
        for (int i = 0; i < n; i++) {
            for (int j = 0; j <= i; j++) {
                double s = c[i][j];
                for (int k = 0; k < j; k++) s -= l[i][k] * l[j][k];
                if (i == j) {
                    if (!(s > 0)) return null;
                    l[i][i] = Math.sqrt(s);
                } else {
                    l[i][j] = s / l[j][j];
                }
            }
        }
        return l;
    }

    /** The solution of A x = b, by Gaussian elimination with partial pivoting; null when A is singular. */
    public static double[] solve(double[][] a, double[] b) {
        final int n = b.length;
        final double[][] m = copy(a);
        final double[] x = b.clone();
        for (int col = 0; col < n; col++) {
            int pivot = col;
            for (int r = col + 1; r < n; r++) if (Math.abs(m[r][col]) > Math.abs(m[pivot][col])) pivot = r;
            if (m[pivot][col] == 0 || !Double.isFinite(m[pivot][col])) return null;
            if (pivot != col) {
                final double[] t = m[pivot];
                m[pivot] = m[col];
                m[col] = t;
                final double tb = x[pivot];
                x[pivot] = x[col];
                x[col] = tb;
            }
            for (int r = col + 1; r < n; r++) {
                final double f = m[r][col] / m[col][col];
                if (f == 0) continue;
                for (int c = col; c < n; c++) m[r][c] -= f * m[col][c];
                x[r] -= f * x[col];
            }
        }
        for (int r = n - 1; r >= 0; r--) {
            double s = x[r];
            for (int c = r + 1; c < n; c++) s -= m[r][c] * x[c];
            x[r] = s / m[r][r];
        }
        return x;
    }

    /** The inverse of A, by Gauss-Jordan elimination with partial pivoting; null when A is singular. */
    public static double[][] inverse(double[][] a) {
        final int n = a.length;
        final double[][] m = copy(a);
        final double[][] inv = identity(n);
        for (int col = 0; col < n; col++) {
            int pivot = col;
            for (int r = col + 1; r < n; r++) if (Math.abs(m[r][col]) > Math.abs(m[pivot][col])) pivot = r;
            if (m[pivot][col] == 0 || !Double.isFinite(m[pivot][col])) return null;
            if (pivot != col) {
                double[] t = m[pivot];
                m[pivot] = m[col];
                m[col] = t;
                t = inv[pivot];
                inv[pivot] = inv[col];
                inv[col] = t;
            }
            final double d = m[col][col];
            for (int c = 0; c < n; c++) {
                m[col][c] /= d;
                inv[col][c] /= d;
            }
            for (int r = 0; r < n; r++) {
                if (r == col) continue;
                final double f = m[r][col];
                if (f == 0) continue;
                for (int c = 0; c < n; c++) {
                    m[r][c] -= f * m[col][c];
                    inv[r][c] -= f * inv[col][c];
                }
            }
        }
        return inv;
    }

    /** The determinant, by the same elimination. */
    public static double determinant(double[][] a) {
        final int n = a.length;
        final double[][] m = copy(a);
        double det = 1;
        for (int col = 0; col < n; col++) {
            int pivot = col;
            for (int r = col + 1; r < n; r++) if (Math.abs(m[r][col]) > Math.abs(m[pivot][col])) pivot = r;
            if (m[pivot][col] == 0) return 0;
            if (pivot != col) {
                final double[] t = m[pivot];
                m[pivot] = m[col];
                m[col] = t;
                det = -det;
            }
            det *= m[col][col];
            for (int r = col + 1; r < n; r++) {
                final double f = m[r][col] / m[col][col];
                for (int c = col; c < n; c++) m[r][c] -= f * m[col][c];
            }
        }
        return det;
    }

    /** A matrix of numbers as a covariance: a number, a vector of variances or a matrix, n x n. */
    public static double[][] covariance(double[][] c, int n) {
        if (c.length == n && c[0].length == n) return c;
        throw new IllegalArgumentException("a covariance of " + n + " numbers needs " + n + " x " + n + " entries");
    }

    /** Symmetrizes in place: (A + A^T) / 2. */
    public static double[][] symmetrize(double[][] a) {
        for (int i = 0; i < a.length; i++) {
            for (int j = i + 1; j < a.length; j++) {
                final double s = 0.5 * (a[i][j] + a[j][i]);
                a[i][j] = s;
                a[j][i] = s;
            }
        }
        return a;
    }
}
