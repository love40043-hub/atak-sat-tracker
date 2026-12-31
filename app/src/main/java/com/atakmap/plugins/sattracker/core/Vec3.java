package com.atakmap.plugins.sattracker.core;

/** 极简三维向量，单位随调用方（km / km/s）。 */
public final class Vec3 {
    public final double x, y, z;

    public Vec3(double x, double y, double z) {
        this.x = x;
        this.y = y;
        this.z = z;
    }

    public Vec3 add(Vec3 o) { return new Vec3(x + o.x, y + o.y, z + o.z); }

    public Vec3 sub(Vec3 o) { return new Vec3(x - o.x, y - o.y, z - o.z); }

    public Vec3 scale(double s) { return new Vec3(x * s, y * s, z * s); }

    public double dot(Vec3 o) { return x * o.x + y * o.y + z * o.z; }

    public double norm() { return Math.sqrt(x * x + y * y + z * z); }

    @Override
    public String toString() {
        return String.format(java.util.Locale.US, "(%.3f, %.3f, %.3f)", x, y, z);
    }
}