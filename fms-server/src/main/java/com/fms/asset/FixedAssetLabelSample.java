package com.fms.asset;

import java.math.BigDecimal;
import java.util.regex.Pattern;

/** 供人工量测的固定标签样张，仅用合成图形。 */
final class FixedAssetLabelSample {
    private static final BigDecimal DEFAULT_SCALE = BigDecimal.valueOf(100);
    private static final BigDecimal INSET = BigDecimal.valueOf(3);
    private static final int SAMPLE_WIDTH = 54;
    private static final int SAMPLE_HEIGHT = 34;
    private static final Pattern DECIMAL = Pattern.compile("[+-]?(?:[0-9]++(?:\\.[0-9]*+)?|\\.[0-9]++)");

    private FixedAssetLabelSample() { }

    static FixedAssetFileResponse render(FixedAssetCalibrationSampleRequest request, FixedAssetLabelLayout layout) {
        boolean qr = layout.fields().stream().anyMatch(area -> area.field() == FixedAssetLabelLayout.Field.QR);
        if (!"SINGLE".equals(request.layout()) || (layout.widthMm().compareTo(BigDecimal.valueOf(60)) == 0
            && layout.heightMm().compareTo(BigDecimal.valueOf(40)) == 0)) {
            return render(new FixedAssetCalibrationSampleRequest(request.tenantCode(), qr ? "QR" : "BARCODE",
                request.layout(), request.scaleX(), request.scaleY(), request.offsetXmm(), request.offsetYmm()));
        }
        // 小幅标签纸的标距按该版真实尺寸缩短，样张标注调整前的毫米数。
        BigDecimal width = layout.widthMm();
        BigDecimal height = layout.heightMm();
        BigDecimal scaleX = decimal(request.scaleX(), DEFAULT_SCALE, "横向比例").movePointLeft(2);
        BigDecimal scaleY = decimal(request.scaleY(), DEFAULT_SCALE, "纵向比例").movePointLeft(2);
        BigDecimal insetX = width.movePointLeft(1);
        BigDecimal insetY = height.movePointLeft(1);
        BigDecimal sampleWidth = width.subtract(insetX.add(insetX));
        BigDecimal sampleHeight = height.subtract(insetY.add(insetY));
        BigDecimal left = insetX.multiply(scaleX).add(decimal(request.offsetXmm(), BigDecimal.ZERO, "横向偏移"));
        BigDecimal top = insetY.multiply(scaleY).add(decimal(request.offsetYmm(), BigDecimal.ZERO, "纵向偏移"));
        if (scaleX.signum() <= 0 || scaleY.signum() <= 0 || left.signum() < 0 || top.signum() < 0
            || left.add(sampleWidth.multiply(scaleX)).compareTo(width) > 0
            || top.add(sampleHeight.multiply(scaleY)).compareTo(height) > 0) {
            throw new IllegalArgumentException("样张超出所选纸张的打印区域，请调整比例或偏移");
        }
        String html = """
            <!doctype html><html lang="zh-CN"><head><meta charset="UTF-8">
            <meta name="viewport" content="width=device-width,initial-scale=1">
            <title>校准样张（非资产标签）</title><style>
            @page{size:%smm %smm;margin:0}
            html,body{margin:0;padding:0;color:#111;background:#fff}
            main{position:relative;width:%smm;height:%smm}
            svg{position:absolute;left:%smm;top:%smm;width:%smm;height:%smm;
                transform-origin:top left;transform:scale(%s,%s);overflow:visible}
            @media screen{main{margin:6mm auto;outline:1px solid #9ca3af}}
            </style></head><body><main>
            <svg viewBox="0 0 100 100" preserveAspectRatio="none" role="img" aria-label="校准样张（非资产标签）">
            <path d="M1 5 V1 H99 V5 M1 1 V99 H5" fill="none" stroke="#111" vector-effect="non-scaling-stroke"/>
            <text x="50" y="17" text-anchor="middle" font-size="9">%s mm 横向</text>
            <text x="9" y="36" font-size="9">%s mm 纵向</text>
            <text x="50" y="60" text-anchor="middle" font-size="10">校准样张</text>
            <text x="50" y="75" text-anchor="middle" font-size="8">非资产标签</text>
            </svg></main></body></html>
            """.formatted(cssNumber(width), cssNumber(height), cssNumber(width), cssNumber(height), cssNumber(left),
                cssNumber(top), cssNumber(sampleWidth), cssNumber(sampleHeight), cssNumber(scaleX), cssNumber(scaleY),
                cssNumber(sampleWidth.multiply(BigDecimal.valueOf(98)).movePointLeft(2)),
                cssNumber(sampleHeight.multiply(BigDecimal.valueOf(98)).movePointLeft(2)));
        return new FixedAssetFileResponse("fixed-asset-label-calibration.html", "text/html;charset=UTF-8", html);
    }

    static FixedAssetFileResponse render(FixedAssetCalibrationSampleRequest request) {
        boolean barcode = "BARCODE".equals(request.style());
        if (!barcode && !"QR".equals(request.style())) {
            throw new IllegalArgumentException("标签样式仅支持条码或二维码");
        }
        boolean single = "SINGLE".equals(request.layout());
        if (!single && request.layout() != null && !"A4".equals(request.layout())) {
            throw new IllegalArgumentException("校准样张仅支持单张或 A4 纸张");
        }
        int printWidth = single ? 60 : 190;
        int printHeight = single ? 40 : 277;
        BigDecimal scaleX = decimal(request.scaleX(), DEFAULT_SCALE, "横向比例").movePointLeft(2);
        BigDecimal scaleY = decimal(request.scaleY(), DEFAULT_SCALE, "纵向比例").movePointLeft(2);
        if (scaleX.signum() <= 0 || scaleY.signum() <= 0) {
            throw new IllegalArgumentException("横向和纵向比例须大于 0");
        }
        // 在打印区左上角缩放后再平移毫米偏移，校验整张样张实际占用的边界。
        BigDecimal left = INSET.multiply(scaleX).add(decimal(request.offsetXmm(), BigDecimal.ZERO, "横向偏移"));
        BigDecimal top = INSET.multiply(scaleY).add(decimal(request.offsetYmm(), BigDecimal.ZERO, "纵向偏移"));
        if (!fits(left, scaleX, SAMPLE_WIDTH, printWidth) || !fits(top, scaleY, SAMPLE_HEIGHT, printHeight)) {
            throw new IllegalArgumentException("样张超出所选纸张的打印区域，请调整比例或偏移");
        }
        String html = """
            <!doctype html><html lang="zh-CN"><head><meta charset="UTF-8">
            <meta name="viewport" content="width=device-width,initial-scale=1">
            <title>校准样张（非资产标签）</title><style>
            @page { size: %s; margin: %s; }
            * { box-sizing: border-box; }
            body { margin: 0; color: #111; font-family: "Microsoft YaHei", "PingFang SC", sans-serif; }
            main { position: relative; }
            @media screen {
              body { padding: 6mm; background: #eef0f2; }
              main { width: %dmm; height: %dmm; margin: auto; background: #fff; }
            }
            @media print { main { position: fixed; inset: 0; overflow: hidden; } }
            .sample {
              position: absolute; left: %smm; top: %smm; width: %dmm; height: %dmm;
              transform-origin: top left; transform: scale(%s, %s); border: .2mm dashed;
              font-size: 2.4mm; line-height: 3mm; white-space: nowrap;
            }
            h1 { position: absolute; left: 4mm; top: 2mm; margin: 0; font-size: 3.1mm; line-height: 4mm; }
            .ruler-x { position: absolute; left: 7mm; top: 10mm; width: 40mm; border-top: .2mm solid; }
            .ruler-x::before, .ruler-x::after {
              content: ""; position: absolute; top: -.9mm; height: 1.6mm; border-left: .2mm solid;
            }
            .ruler-x::before { left: -.1mm; }
            .ruler-x::after { right: -.1mm; }
            .ruler-x span { display: block; margin-top: .8mm; text-align: center; }
            .ruler-y { position: absolute; left: 7mm; top: 10mm; height: 20mm; border-left: .2mm solid; }
            .ruler-y::before, .ruler-y::after {
              content: ""; position: absolute; left: -.9mm; width: 1.6mm; border-top: .2mm solid;
            }
            .ruler-y::before { top: -.1mm; }
            .ruler-y::after { bottom: -.1mm; }
            .ruler-y span { position: absolute; left: 1.3mm; top: 8.5mm; }
            .style-preview { position: absolute; left: 21mm; top: 16mm; width: 25mm; text-align: center; }
            .marker { position: relative; height: 7mm; margin: 0 auto .5mm; }
            .barcode { display: flex; align-items: center; justify-content: center; gap: 1mm; }
            .barcode i { height: 5mm; border-left: .6mm solid; }
            .barcode i:nth-child(even) { border-left-width: 1mm; }
            .qr { width: 7mm; }
            .qr i { position: absolute; width: 2.6mm; height: 2.6mm; border: .6mm solid; }
            .qr i:nth-child(1) { left: 0; top: 0; }
            .qr i:nth-child(2) { right: 0; top: 0; }
            .qr i:nth-child(3) { left: 0; bottom: 0; }
            .note { position: absolute; right: 3mm; bottom: 1mm; font-size: 2.2mm; }
            </style></head><body><main><section class="sample">
            <h1>校准样张（非资产标签）</h1>
            <div class="ruler-x"><span>40 mm</span></div><div class="ruler-y"><span>20 mm</span></div>
            <div class="style-preview"><div class="marker %s" aria-hidden="true">%s</div>%s样式示意</div>
            <div class="note">标距为调整前尺寸，请按实际大小打印</div>
            </section></main></body></html>
            """.formatted(single ? "60mm 40mm" : "A4 portrait", single ? "0" : "10mm", printWidth, printHeight,
                cssNumber(left), cssNumber(top), SAMPLE_WIDTH, SAMPLE_HEIGHT, cssNumber(scaleX), cssNumber(scaleY),
                barcode ? "barcode" : "qr", "<i></i>".repeat(barcode ? 7 : 3), barcode ? "条码" : "二维码");
        return new FixedAssetFileResponse("fixed-asset-label-calibration.html", "text/html;charset=UTF-8", html);
    }

    private static BigDecimal decimal(String raw, BigDecimal defaultValue, String name) {
        if (raw == null) {
            return defaultValue;
        }
        if (!DECIMAL.matcher(raw).matches()) {
            throw new IllegalArgumentException(name + "须为十进制数值");
        }
        return new BigDecimal(raw);
    }

    private static boolean fits(BigDecimal start, BigDecimal scale, int nominalSize, int printSize) {
        return start.signum() >= 0
            && start.add(scale.multiply(BigDecimal.valueOf(nominalSize))).compareTo(BigDecimal.valueOf(printSize)) <= 0;
    }

    private static String cssNumber(BigDecimal number) {
        return number.stripTrailingZeros().toPlainString();
    }
}
