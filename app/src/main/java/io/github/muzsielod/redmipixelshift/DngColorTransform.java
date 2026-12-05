package io.github.muzsielod.redmipixelshift;

import java.io.IOException;

/**
 * Builds the DNG forward-matrix camera-to-XYZ-D50 transform.
 *
 * The transform follows the DNG 1.4 forward-matrix path:
 * FM * D * inverse(AB * CC), with dual-illuminant interpolation.
 */
final class DngColorTransform {
    private static final double[][] XYZ_D50_TO_SRGB = {
            {3.1338561, -1.6168667, -0.4906146},
            {-0.9787684, 1.9161415, 0.0334540},
            {0.0719453, -0.2289914, 1.4052427}
    };

    final double[][] cameraToXyzD50;
    final double[][] cameraToLinearSrgb;
    final double interpolationWeight;
    final double estimatedWhiteKelvin;

    private DngColorTransform(double[][] cameraToXyzD50, double weight, double kelvin) {
        this.cameraToXyzD50 = copy(cameraToXyzD50);
        this.cameraToLinearSrgb = multiply(XYZ_D50_TO_SRGB, cameraToXyzD50);
        this.interpolationWeight = weight;
        this.estimatedWhiteKelvin = kelvin;
    }

    static DngColorTransform create(DngMetadataInspector.Analysis a) throws IOException {
        if (a == null) throw new IOException("DNG color metadata is unavailable.");
        requireVector(a.asShotNeutral, 3, "AsShotNeutral");
        requireVector(a.analogBalance, 3, "AnalogBalance");
        requireVector(a.colorMatrix1, 9, "ColorMatrix1");
        requireVector(a.colorMatrix2, 9, "ColorMatrix2");
        requireVector(a.cameraCalibration1, 9, "CameraCalibration1");
        requireVector(a.cameraCalibration2, 9, "CameraCalibration2");
        requireVector(a.forwardMatrix1, 9, "ForwardMatrix1");
        requireVector(a.forwardMatrix2, 9, "ForwardMatrix2");
        if (a.calibrationIlluminant1 == null || a.calibrationIlluminant2 == null) {
            throw new IOException("Both DNG calibration illuminants are required for dual-illuminant rendering.");
        }

        double t = 0.5;
        double kelvin = 5000.0;
        double[] neutral = a.asShotNeutral.clone();
        double[] analog = a.analogBalance.clone();
        for (double v : neutral) {
            if (v <= 0) throw new IOException("AsShotNeutral must contain positive camera-neutral values.");
        }
        for (double v : analog) {
            if (v <= 0) throw new IOException("AnalogBalance must contain positive gains.");
        }
        double[][] cm1 = matrix(a.colorMatrix1), cm2 = matrix(a.colorMatrix2);
        double[][] cc1 = matrix(a.cameraCalibration1), cc2 = matrix(a.cameraCalibration2);
        double[][] fm1 = matrix(a.forwardMatrix1), fm2 = matrix(a.forwardMatrix2);
        double[][] ab = diagonal(analog);
        int[] planeForColor = {-1, -1, -1};
        if (a.mosaic == null || a.mosaic.planeColors == null || a.mosaic.planeColors.length != 3) {
            throw new IOException("DNG CFA plane-to-color mapping is unavailable.");
        }
        for (int plane = 0; plane < 3; plane++) {
            int color = a.mosaic.planeColors[plane];
            if (color < 0 || color > 2 || planeForColor[color] != -1) {
                throw new IOException("DNG color rendering requires one red, green and blue CFA plane.");
            }
            planeForColor[color] = plane;
        }

        // Iterate because the interpolated ColorMatrix is itself needed to
        // infer the scene white point from AsShotNeutral.
        for (int i = 0; i < 5; i++) {
            double[][] cm = lerp(cm1, cm2, t);
            double[][] cc = lerp(cc1, cc2, t);
            double[][] xyzToCamera = multiply(multiply(ab, cc), cm);
            double[] xyz = multiply(invert(xyzToCamera), neutral);
            kelvin = correlatedColorTemperature(xyz);
            t = interpolationWeight(kelvin,
                    illuminantKelvin(a.calibrationIlluminant1),
                    illuminantKelvin(a.calibrationIlluminant2));
        }

        double[][] cc = lerp(cc1, cc2, t);
        double[][] fm = lerp(fm1, fm2, t);
        double[][] abCc = multiply(ab, cc);
        double[] referenceNeutral = multiply(invert(abCc), neutral);
        for (double v : referenceNeutral) {
            if (!Double.isFinite(v) || v <= 0) {
                throw new IOException("DNG calibration produced an invalid reference-camera neutral.");
            }
        }
        double[][] d = diagonal(new double[]{
                1.0 / referenceNeutral[0],
                1.0 / referenceNeutral[1],
                1.0 / referenceNeutral[2]
        });
        double[][] cameraToXyz = multiply(multiply(fm, d), invert(abCc));
        validateMatrix(cameraToXyz, "DNG camera-to-XYZ transform");
        DngColorTransform result = new DngColorTransform(cameraToXyz, t, kelvin);
        // The demosaicer emits RGB order, while DNG matrices are ordered by
        // ColorPlanes. Reorder the transform columns using CFAPlaneColor.
        for (int row = 0; row < 3; row++) {
            double[] original = result.cameraToLinearSrgb[row].clone();
            for (int color = 0; color < 3; color++) {
                result.cameraToLinearSrgb[row][color] = original[planeForColor[color]];
            }
        }
        return result;
    }

    double[] toLinearSrgb(double red, double green, double blue) {
        double[] out = new double[3];
        toLinearSrgb(red, green, blue, out);
        return out;
    }

    void toLinearSrgb(double red, double green, double blue, double[] out) {
        if (out == null || out.length < 3) throw new IllegalArgumentException("Three output values are required.");
        double[] m0 = cameraToLinearSrgb[0];
        double[] m1 = cameraToLinearSrgb[1];
        double[] m2 = cameraToLinearSrgb[2];
        out[0] = m0[0] * red + m0[1] * green + m0[2] * blue;
        out[1] = m1[0] * red + m1[1] * green + m1[2] * blue;
        out[2] = m2[0] * red + m2[1] * green + m2[2] * blue;
    }

    static double interpolationWeight(double targetKelvin, double firstKelvin, double secondKelvin) {
        double targetMired = 1_000_000.0 / targetKelvin;
        double firstMired = 1_000_000.0 / firstKelvin;
        double secondMired = 1_000_000.0 / secondKelvin;
        double denominator = secondMired - firstMired;
        if (Math.abs(denominator) < 1e-12) return 0.0;
        return Math.max(0.0, Math.min(1.0, (targetMired - firstMired) / denominator));
    }

    static double illuminantKelvin(int code) throws IOException {
        switch (code) {
            case 1: return 5500.0; // Daylight
            case 2: return 4200.0; // Fluorescent
            case 3: return 3450.0; // Tungsten
            case 4: return 2940.0; // Flash
            case 9: return 5500.0; // Fine weather
            case 10: return 6500.0; // Cloudy
            case 11: return 7500.0; // Shade
            case 12: return 6400.0; // Daylight fluorescent
            case 13: return 5000.0; // Day white fluorescent
            case 14: return 4200.0; // Cool white fluorescent
            case 15: return 3500.0; // White fluorescent
            case 16: return 3000.0; // Warm white fluorescent
            case 17: return 2856.0; // Standard light A
            case 18: return 4874.0; // Standard light B
            case 19: return 6774.0; // Standard light C
            case 20: return 5503.0; // D55
            case 21: return 6504.0; // D65
            case 22: return 7504.0; // D75
            case 23: return 5003.0; // D50
            case 24: return 3200.0; // ISO studio tungsten
            case 255: throw new IOException("Custom DNG calibration illuminant requires an explicit white-point value.");
            default: throw new IOException("Unsupported DNG CalibrationIlluminant code: " + code);
        }
    }

    private static double correlatedColorTemperature(double[] xyz) throws IOException {
        double sum = xyz[0] + xyz[1] + xyz[2];
        if (!Double.isFinite(sum) || Math.abs(sum) < 1e-12) {
            throw new IOException("AsShotNeutral did not produce a valid XYZ white point.");
        }
        double x = xyz[0] / sum, y = xyz[1] / sum;
        double denominator = 0.1858 - y;
        if (!Double.isFinite(x) || !Double.isFinite(y) || Math.abs(denominator) < 1e-7) {
            throw new IOException("Unable to estimate the DNG scene white point.");
        }
        double n = (x - 0.3320) / denominator;
        double kelvin = 449.0 * n * n * n + 3525.0 * n * n + 6823.3 * n + 5520.33;
        if (!Double.isFinite(kelvin) || kelvin < 1000.0 || kelvin > 50000.0) {
            throw new IOException("Estimated DNG white-point temperature is outside the supported range.");
        }
        return kelvin;
    }

    private static void requireVector(double[] v, int length, String name) throws IOException {
        if (v == null || v.length != length) throw new IOException(name + " is missing or has an invalid length.");
        for (double x : v) if (!Double.isFinite(x)) throw new IOException(name + " contains a non-finite value.");
    }

    private static void validateMatrix(double[][] m, String name) throws IOException {
        for (double[] row : m) for (double v : row) {
            if (!Double.isFinite(v)) throw new IOException(name + " contains a non-finite value.");
        }
        if (Math.abs(determinant(m)) < 1e-12) throw new IOException(name + " is singular.");
    }

    private static double[][] matrix(double[] a) {
        return new double[][]{{a[0],a[1],a[2]},{a[3],a[4],a[5]},{a[6],a[7],a[8]}};
    }

    private static double[][] diagonal(double[] a) {
        return new double[][]{{a[0],0,0},{0,a[1],0},{0,0,a[2]}};
    }

    private static double[][] lerp(double[][] a, double[][] b, double t) {
        double[][] out = new double[3][3];
        for (int r=0;r<3;r++) for (int c=0;c<3;c++) out[r][c]=a[r][c]+(b[r][c]-a[r][c])*t;
        return out;
    }

    private static double[][] multiply(double[][] a, double[][] b) {
        double[][] out = new double[3][3];
        for(int r=0;r<3;r++) for(int c=0;c<3;c++) for(int k=0;k<3;k++) out[r][c]+=a[r][k]*b[k][c];
        return out;
    }

    private static double[] multiply(double[][] a, double[] b) {
        double[] out = new double[3];
        for(int r=0;r<3;r++) for(int c=0;c<3;c++) out[r]+=a[r][c]*b[c];
        return out;
    }

    private static double[][] invert(double[][] a) throws IOException {
        double det=determinant(a);
        if(!Double.isFinite(det)||Math.abs(det)<1e-12) throw new IOException("DNG color matrix is singular or ill-conditioned.");
        double[][] o=new double[3][3];
        o[0][0]=(a[1][1]*a[2][2]-a[1][2]*a[2][1])/det;
        o[0][1]=(a[0][2]*a[2][1]-a[0][1]*a[2][2])/det;
        o[0][2]=(a[0][1]*a[1][2]-a[0][2]*a[1][1])/det;
        o[1][0]=(a[1][2]*a[2][0]-a[1][0]*a[2][2])/det;
        o[1][1]=(a[0][0]*a[2][2]-a[0][2]*a[2][0])/det;
        o[1][2]=(a[0][2]*a[1][0]-a[0][0]*a[1][2])/det;
        o[2][0]=(a[1][0]*a[2][1]-a[1][1]*a[2][0])/det;
        o[2][1]=(a[0][1]*a[2][0]-a[0][0]*a[2][1])/det;
        o[2][2]=(a[0][0]*a[1][1]-a[0][1]*a[1][0])/det;
        return o;
    }

    private static double determinant(double[][] a) {
        return a[0][0]*(a[1][1]*a[2][2]-a[1][2]*a[2][1])
                -a[0][1]*(a[1][0]*a[2][2]-a[1][2]*a[2][0])
                +a[0][2]*(a[1][0]*a[2][1]-a[1][1]*a[2][0]);
    }

    private static double[][] copy(double[][] a) {
        double[][] out=new double[3][3];
        for(int r=0;r<3;r++) System.arraycopy(a[r],0,out[r],0,3);
        return out;
    }
}
