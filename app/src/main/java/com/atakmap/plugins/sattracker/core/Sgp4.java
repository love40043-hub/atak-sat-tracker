package com.atakmap.plugins.sattracker.core;

import static java.lang.Math.abs;
import static java.lang.Math.atan2;
import static java.lang.Math.cos;
import static java.lang.Math.pow;
import static java.lang.Math.sin;
import static java.lang.Math.sqrt;

/**
 * 近地轨道 SGP4 传播（Vallado 2006 版数值模型），地球半径 6378.135km。
 *
 * 覆盖范围：周期 < 225min 的 LEO（ISS、天宫、NOAA/ Meteor、业余无线电卫星等）。
 * 不含 SDP4 深空项，GEO/IGSO/GPS/北斗 MEO 这类高轨卫星会有明显误差，
 * 界面上建议标注"仅近地轨道"。
 *
 * 输出为 TEME 系，需配合 Astro 做 GMST 旋转才能变 ECEF。
 */
public final class Sgp4 {

    private static final double XKE = 0.743669161e-1;
    private static final double J2 = 0.001082616;
    private static final double J3 = -0.00000253881;
    private static final double J4 = -0.00000165597;
    private static final double J3OJ2 = J3 / J2;
    private static final double CK2 = 0.5 * J2;
    private static final double CK4 = -0.375 * J4;
    private static final double RE = 6378.135;
    private static final double VKMPERSEC = RE * XKE / 60.0;
    private static final double TWO_PI = 2.0 * Math.PI;
    private static final double X2O3 = 2.0 / 3.0;

    // 平均元素
    private double ecco, argpo, inclo, mo, no, nodeo, bstar;

    // 初始化派生量
    private boolean isimp;
    private double cc1, cc4, cc5, d2, d3, d4, delmo, eta, argpdot, omgcof,
            sinmao, t2cof, t3cof, t4cof, t5cof, x1mth2, x7thm1, mdot, nodedot,
            xlcof, xmcof, nodecf, aycof, sfour, qzms24, tsi, coef, coef1,
            con41, con42, cosio, cosio2, sinio, psisq, etasq, eeta, posq, rp,
            ao, omeosq, rteosq, noUnkozai;

    public boolean initialized;

    /** 用解析好的 TLE 初始化，返回是否成功。 */
    public boolean init(Tle t) {
        try {
            ecco = t.ecco;
            argpo = t.argpo;
            inclo = t.inclo;
            mo = t.mo;
            nodeo = t.nodeo;
            bstar = t.bstar;

            double noKozai = t.noRevDay * TWO_PI / 1440.0;
            no = noKozai;

            double eccsq = ecco * ecco;
            omeosq = 1.0 - eccsq;
            if (omeosq <= 0) return false;
            rteosq = sqrt(omeosq);
            cosio = cos(inclo);
            cosio2 = cosio * cosio;

            double ak = pow(XKE / noKozai, X2O3);
            double d1 = 0.75 * J2 * (3.0 * cosio2 - 1.0) / (rteosq * omeosq);
            double del = d1 / (ak * ak);
            double adel = ak * (1.0 - del * del - del * (1.0 / 3.0 + 134.0 * del * del / 81.0));
            del = d1 / (adel * adel);
            noUnkozai = noKozai / (1.0 + del);

            ao = pow(XKE / noUnkozai, X2O3);
            sinio = sin(inclo);
            double po = ao * omeosq;
            con42 = 1.0 - 5.0 * cosio2;
            con41 = -con42 - cosio2 - cosio2;
            posq = po * po;
            rp = ao * (1.0 - ecco);

            sfour = 78.0 / RE + 1.0;
            qzms24 = pow((120.0 - 78.0) / RE, 4.0);
            double perige = (rp - 1.0) * RE;
            if (perige < 156.0) {
                sfour = perige - 78.0;
                if (perige < 98.0) sfour = 20.0;
                qzms24 = pow((120.0 - sfour) / RE, 4.0);
                sfour = sfour / RE + 1.0;
            }

            double pinvsq = 1.0 / posq;
            tsi = 1.0 / (ao - sfour);
            eta = ao * ecco * tsi;
            etasq = eta * eta;
            eeta = ecco * eta;
            psisq = abs(1.0 - etasq);
            coef = qzms24 * pow(tsi, 4.0);
            coef1 = coef / pow(psisq, 3.5);

            // cc2 是"每单位 bstar"的阻力系数，cc1 = bstar * cc2（漏乘 bstar 会让阻力项放大上万倍）
            double cc2 = coef1 * noUnkozai * (ao * (1.0 + 1.5 * etasq + eeta * (4.0 + etasq))
                    + 0.375 * J2 * tsi / psisq * con41 * (8.0 + 3.0 * etasq * (8.0 + etasq)));
            cc1 = bstar * cc2;
            cc4 = 2.0 * noUnkozai * coef1 * ao * omeosq * (eta * (2.0 + 0.5 * etasq)
                    + ecco * (0.5 + 2.0 * etasq)
                    - J2 * tsi / (ao * psisq) * (-3.0 * con41 * (1.0 - 2.0 * eeta + etasq * (1.5 - 0.5 * eeta))
                    + 0.75 * con42 * (2.0 * etasq - eeta * (1.0 + etasq)) * cos(2.0 * argpo)));
            cc5 = 2.0 * coef1 * ao * omeosq * (1.0 + 2.75 * (etasq + eeta) + eeta * etasq);

            // 长期项系数沿用 J2/J4（与 Vallado 验证例逐位吻合，勿改成 CK2）
            double cosio4 = cosio2 * cosio2;
            double temp1 = 1.5 * J2 * pinvsq * noUnkozai;
            double temp2 = 0.5 * temp1 * J2 * pinvsq;
            double temp3 = -0.46875 * J4 * pinvsq * pinvsq * noUnkozai;

            mdot = noUnkozai + 0.5 * temp1 * rteosq * con41
                    + 0.0625 * temp2 * rteosq * (13.0 - 78.0 * cosio2 + 137.0 * cosio4);
            argpdot = -0.5 * temp1 * con42
                    + 0.0625 * temp2 * (7.0 - 114.0 * cosio2 + 395.0 * cosio4)
                    + temp3 * (3.0 - 36.0 * cosio2 + 49.0 * cosio4);
            double xhdot1 = -temp1 * cosio;
            nodedot = xhdot1 + (0.5 * temp2 * (4.0 - 19.0 * cosio2)
                    + 2.0 * temp3 * (3.0 - 7.0 * cosio2)) * cosio;

            isimp = rp < (220.0 / RE + 1.0);

            double cc3 = 0.0;
            if (ecco > 1.0e-4) cc3 = -2.0 * coef * tsi * J3OJ2 * noUnkozai * sinio / ecco;

            x1mth2 = 1.0 - cosio2;
            omgcof = bstar * cc3 * cos(argpo);
            xmcof = 0.0;
            if (ecco > 1.0e-4) xmcof = -X2O3 * coef * bstar * cc3 / ecco;
            nodecf = 3.5 * omeosq * xhdot1 * cc1;
            t2cof = 1.5 * cc1;
            xlcof = (abs(cosio + 1.0) > 1.5e-12)
                    ? -0.25 * J3OJ2 * sinio * (3.0 + 5.0 * cosio) / (1.0 + cosio)
                    : -0.25 * J3OJ2 * sinio * (3.0 + 5.0 * cosio) / 1.5e-12;
            aycof = -0.5 * J3OJ2 * sinio;
            delmo = pow(1.0 + eta * cos(mo), 3.0);
            sinmao = sin(mo);
            x7thm1 = 7.0 * cosio2 - 1.0;

            if (!isimp) {
                double cc1sq = cc1 * cc1;
                d2 = 4.0 * ao * tsi * cc1sq;
                double tmp = d2 * tsi * cc1 / 3.0;
                d3 = (17.0 * ao + sfour) * tmp;
                d4 = 0.5 * tmp * ao * tsi * (221.0 * ao + 31.0 * sfour) * cc1;
                t3cof = d2 + 2.0 * cc1sq;
                t4cof = 0.25 * (3.0 * d3 + cc1 * (12.0 * d2 + 10.0 * cc1sq));
                t5cof = 0.2 * (3.0 * d4 + 12.0 * cc1 * d3 + 6.0 * d2 * d2
                        + 15.0 * cc1sq * (2.0 * d2 + cc1sq));
            }

            initialized = true;
            return true;
        } catch (Exception e) {
            initialized = false;
            return false;
        }
    }

    /**
     * 传播到 TLE 历元后 tsince 分钟。
     *
     * @return 长度 6 的数组 {x,y,z,vx,vy,vz}，位置 km、速度 km/s，TEME 系；
     *         失败返回 null。
     */
    public double[] propagate(double tsince) {
        if (!initialized) return null;
        try {
            double xmdf = mo + mdot * tsince;
            double argpdf = argpo + argpdot * tsince;
            double nodedf = nodeo + nodedot * tsince;
            double argpm = argpdf;
            double mm = xmdf;
            double t2 = tsince * tsince;
            double nodem = nodedf + nodecf * t2;
            double tempa = 1.0 - cc1 * tsince;
            double tempe = bstar * cc4 * tsince;
            double templ = t2cof * t2;

            if (!isimp) {
                double delomg = omgcof * tsince;
                double d3t = 1.0 + eta * cos(xmdf);
                double delm = xmcof * (d3t * d3t * d3t - delmo);
                double tmp = delomg + delm;
                mm = xmdf + tmp;
                argpm = argpdf - tmp;
                double t3 = t2 * tsince;
                double t4 = t3 * tsince;
                tempa = tempa - d2 * t2 - d3 * t3 - d4 * t4;
                tempe = tempe + bstar * cc5 * (sin(mm) - sinmao);
                templ = templ + t3cof * t3 + t4 * (t4cof + tsince * t5cof);
            }

            double nm = noUnkozai;
            double em = ecco;
            double inclm = inclo;

            double am = pow(XKE / nm, X2O3) * tempa * tempa;
            nm = XKE / pow(am, 1.5);
            em -= tempe;
            if (em >= 1.0 || em < -0.001) return null;
            if (em < 1.0e-6) em = 1.0e-6;

            mm += noUnkozai * templ;
            double xlm = mm + argpm + nodem;
            nodem = mod(nodem, TWO_PI);
            argpm = mod(argpm, TWO_PI);
            xlm = mod(xlm, TWO_PI);
            mm = mod(xlm - argpm - nodem, TWO_PI);

            double sinim = sin(inclm);
            double cosim = cos(inclm);

            double axnl = em * cos(argpm);
            double tmp = 1.0 / (am * (1.0 - em * em));
            double aynl = em * sin(argpm) + tmp * aycof;
            double xl = mm + argpm + nodem + tmp * xlcof * axnl;

            double u = mod(xl - nodem, TWO_PI);
            double eo1 = u;
            double tem5 = 9999.9;
            int ktr = 1;
            double sineo1 = 0, coseo1 = 0;
            while (abs(tem5) >= 1.0e-12 && ktr <= 10) {
                sineo1 = sin(eo1);
                coseo1 = cos(eo1);
                tem5 = 1.0 - coseo1 * axnl - sineo1 * aynl;
                tem5 = (u - aynl * coseo1 + axnl * sineo1 - eo1) / tem5;
                if (abs(tem5) >= 0.95) tem5 = tem5 > 0 ? 0.95 : -0.95;
                eo1 += tem5;
                ktr++;
            }
            sineo1 = sin(eo1);
            coseo1 = cos(eo1);

            double ecose = axnl * coseo1 + aynl * sineo1;
            double esine = axnl * sineo1 - aynl * coseo1;
            double el2 = axnl * axnl + aynl * aynl;
            double pl = am * (1.0 - el2);
            if (pl < 0) return null;

            double rl = am * (1.0 - ecose);
            double rdotl = sqrt(am) * esine / rl;
            double rvdotl = sqrt(pl) / rl;
            double betal = sqrt(1.0 - el2);
            tmp = esine / (1.0 + betal);
            double sinu = am / rl * (sineo1 - aynl - axnl * tmp);
            double cosu = am / rl * (coseo1 - axnl + aynl * tmp);
            double su = atan2(sinu, cosu);

            double sin2u = 2.0 * cosu * sinu;
            double cos2u = 1.0 - 2.0 * sinu * sinu;

            tmp = 1.0 / pl;
            double temp1 = 0.5 * J2 * tmp;
            double temp2 = temp1 * tmp;

            double mrt = rl * (1.0 - 1.5 * temp2 * betal * con41) + 0.5 * temp1 * x1mth2 * cos2u;
            su = su - 0.25 * temp2 * x7thm1 * sin2u;
            double xnode = nodem + 1.5 * temp2 * cosim * sin2u;
            double xinc = inclm + 1.5 * temp2 * cosim * sinim * cos2u;
            double mvt = rdotl - nm * temp1 * x1mth2 * sin2u / XKE;
            double rvdot = rvdotl + nm * temp1 * (x1mth2 * cos2u + 1.5 * con41) / XKE;

            double sinsu = sin(su);
            double cossu = cos(su);
            double snod = sin(xnode);
            double cnod = cos(xnode);
            double sini = sin(xinc);
            double cosi = cos(xinc);

            double xmx = -snod * cosi;
            double xmy = cnod * cosi;
            double ux = xmx * sinsu + cnod * cossu;
            double uy = xmy * sinsu + snod * cossu;
            double uz = sini * sinsu;
            double vx = xmx * cossu - cnod * sinsu;
            double vy = xmy * cossu - snod * sinsu;
            double vz = sini * cossu;

            double r = mrt * RE;
            double[] out = new double[6];
            out[0] = r * ux;
            out[1] = r * uy;
            out[2] = r * uz;
            out[3] = (mvt * ux + rvdot * vx) * VKMPERSEC;
            out[4] = (mvt * uy + rvdot * vy) * VKMPERSEC;
            out[5] = (mvt * uz + rvdot * vz) * VKMPERSEC;
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    private static double mod(double a, double m) {
        double r = a % m;
        return r < 0 ? r + m : r;
    }
}