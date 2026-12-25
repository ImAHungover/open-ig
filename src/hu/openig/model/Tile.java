/*
 * Copyright 2008-present, David Karnok & Contributors
 * The file is part of the Open Imperium Galactica project.
 *
 * The code should be distributed under the LGPL license.
 * See http://www.gnu.org/licenses/lgpl.html for details.
 */

package hu.openig.model;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.util.Arrays;

import hu.openig.utils.ImageUtils;

/**
 * A tiled object.
 * @author akarnokd, 2010.01.07.
 */
public class Tile {
    /** The tile width, points top-right, e.g. in &lt;> the length of the //. */
    public final int width;
    /** The tile height, points bottom-right, e.e. in &lt;> the length of the \\ sides. */
    public final int height;
    /** The entire reference tile image. Can be shared freely between copies. */
    public final int[] image;
    /** The overlay image for lights turned on. Can be shared freely between copies. */
    public final int[] lightMap;
    /** The logical (1x) image width. */
    public final int imageWidth;
    /** The logical (1x) image height. */
    public final int imageHeight;
    /** The physical source image width in pixels. */
    public final int pixelWidth;
    /** The physical source image height in pixels. */
    public final int pixelHeight;
    /** The integer HD upscale factor (1 for original, 2 for 2x, 4 for 4x). */
    public final int hdScale;
    /** The current alpha level of the image. */
    public float alpha = 1;
    /** The alpha percent on which the light map should be applied. */
    public static final float LIGHT_THRESHOLD = 0.65f;
    /** The cached alpha level. */
    protected float cachedAlpha = -1;
    /** The minimum alpha value ever. */
    public static final float MIN_ALPHA = 0.35f;
    /** The shared working buffer. Therefore, the alpha adjustments should be done in a single thread! */
    private static final ThreadLocal<int[][]> WORK = new ThreadLocal<int[][]>() {
        @Override
        protected int[][] initialValue() {
            int[][] workarea = new int[1][];
            workarea[0] = new int[512 * 512];
            return workarea;
        }
    };
    /** The strip cache. */
    public ImageStrip[] stripCache;
    /**
     * Constructor. Sets the fields.
     * @param width the width in top-right angle.
     * @param height the height in bottom right angle.
     * @param image the entire tile image.
     * @param lightMap the image for lights turned on
     */
    public Tile(int width, int height, BufferedImage image, BufferedImage lightMap) {
        this.width = width;
        this.height = height;
        this.pixelWidth = image.getWidth();
        this.pixelHeight = image.getHeight();
        int expected1xW = Math.max(1, (width - 1) * 30 + (height - 1) * 28 + 56);
        this.hdScale = Math.max(1, Math.round((float)this.pixelWidth / expected1xW));
        this.imageWidth = Math.max(1, this.pixelWidth / this.hdScale);
        this.imageHeight = Math.max(1, this.pixelHeight / this.hdScale);
        // use ARGB images for the base
        this.image = new int[this.pixelWidth * this.pixelHeight];
        image.getRGB(0, 0, this.pixelWidth, this.pixelHeight, this.image, 0, this.pixelWidth);
        if (hdScale > 1) {
            hardenEdges(this.image, this.pixelWidth);
        }
        if (WORK.get()[0].length < this.image.length) {
            WORK.get()[0] = new int[this.image.length];
        }
        stripCache = new ImageStrip[width + height - 1];
        if (lightMap != null && lightMap.getWidth() == this.pixelWidth && lightMap.getHeight() == this.pixelHeight) {
            this.lightMap = createLightmapRLE(lightMap);
        } else {
            this.lightMap = null;
        }
        prepareStripCache();
    }
    /**
     * Make the soft edge pixels of a HD image fully solid or fully transparent, because
     * the light computation draws every non-transparent pixel as solid. The upscaled edges
     * are faded to black, therefore, they take the color of their solid neighbors.
     * @param pixels the ARGB pixels to change in place
     * @param width the image width in pixels
     */
    static void hardenEdges(int[] pixels, int width) {
        int[] src = pixels.clone();
        for (int i = 0; i < src.length; i++) {
            int a = src[i] >>> 24;
            if (a < 32) {
                pixels[i] = 0;
            } else if (a < 240) {
                int r = 0;
                int g = 0;
                int b = 0;
                int n = 0;
                for (int y = Math.max(0, i / width - 2); y <= Math.min(src.length / width - 1, i / width + 2); y++) {
                    for (int x = Math.max(0, i % width - 2); x <= Math.min(width - 1, i % width + 2); x++) {
                        int c = src[y * width + x];
                        if ((c >>> 24) >= 240) {
                            r += (c >> 16) & 0xFF;
                            g += (c >> 8) & 0xFF;
                            b += c & 0xFF;
                            n++;
                        }
                    }
                }
                pixels[i] = n == 0 ? 0 : 0xFF000000 | (r / n << 16) | (g / n << 8) | (b / n);
            }
        }
    }
    /**
     * Put a light pixel over a base pixel. Soft HD light pixels are already faded to black.
     * @param base the base ARGB color
     * @param light the light ARGB color
     * @return the combined color
     */
    static int addLight(int base, int light) {
        int a = light >>> 24;
        if (a == 255) {
            return light;
        }
        if ((base >>> 24) == 0) {
            return base;
        }
        int b = 255 - a;
        return 0xFF000000
        | (Math.min(255, ((light >> 16) & 0xFF) + ((base >> 16) & 0xFF) * b / 255) << 16)
        | (Math.min(255, ((light >> 8) & 0xFF) + ((base >> 8) & 0xFF) * b / 255) << 8)
        | Math.min(255, (light & 0xFF) + (base & 0xFF) * b / 255);
    }
    /**
     * Create a run-length encoded light map from the sparse buffered image.
     * @param lightMap the original buffered image
     * @return the array containing [index,color] pairs subsequently
     */
    private static int[] createLightmapRLE(BufferedImage lightMap) {
        int[] w = WORK.get()[0];
        lightMap.getRGB(0, 0, lightMap.getWidth(), lightMap.getHeight(), w, 0, lightMap.getWidth());
        int[] result = new int[512];
        int count = 0;
        for (int i = 0; i < lightMap.getWidth() * lightMap.getHeight(); i++) {
            if (w[i] != 0) {
                if (count + 2 >= result.length) {
                    result = Arrays.copyOf(result, result.length * 3 / 2);
                }
                result[count] = i;
                result[count + 1] = w[i];
                count += 2;
            }
        }
        return Arrays.copyOf(result, count);
    }
    /**
     * Copy constructor.
     * @param other the other tile
     */
    protected Tile(Tile other) {
        this.width = other.width;
        this.height = other.height;
        this.image = other.image;
        this.imageWidth = other.imageWidth;
        this.imageHeight = other.imageHeight;
        this.pixelWidth = other.pixelWidth;
        this.pixelHeight = other.pixelHeight;
        this.hdScale = other.hdScale;
        this.lightMap = other.lightMap;
        this.alpha = other.alpha;
        this.stripCache = new ImageStrip[width + height - 1];
        prepareStripCache();
    }
    /**
     * Create a copy of this tile.
     * @return the tile
     */
    public Tile copy() {
        return new Tile(this);
    }
    /**
     * Check if the image is solid at a 1x position; positions outside are moved to the nearest edge.
     * @param x the x coordinate in 1x pixels
     * @param y the y coordinate in 1x pixels
     * @return true if not transparent
     */
    public boolean isOpaque(int x, int y) {
        int px = Math.max(0, Math.min(x, imageWidth - 1)) * hdScale;
        int py = Math.max(0, Math.min(y, imageHeight - 1)) * hdScale;
        return (image[py * pixelWidth + px] & 0xFF000000) != 0;
    }
    /**
     * Get a strip of the cached image.
     * @param stripIndex the strip index. Strips are indexed from left to right
     * @return the partial image
     */
    public ImageStrip getStrip(int stripIndex) {
        if (hasAlphaChanged()) {
            computeImageWithLights();
        }
        return stripCache[stripIndex];
    }
    /**
     * Check if the alpha level has changed since the last request for strip?
     * @return true if changed
     */
    protected boolean hasAlphaChanged() {
        return alpha - cachedAlpha >= 0.001 || alpha - cachedAlpha <= -0.001;
    }
    /**
     * Create an alpha blent image from the reference tile image.
     */
    protected void computeImageWithLights() {
        // apply light map if exists?
        applyLightMap();
        // compute strips
        createStrips();
        cachedAlpha = alpha;
    }
    /**
     * Create the rendering helper strips of the image.
     */
    private void createStrips() {
        int[] w = WORK.get()[0];
        if (w.length < this.image.length) {
            w = new int[this.image.length];
            WORK.get()[0] = w;
        }
        if (stripCache.length == 1) {
            stripCache[0].image.setRGB(0, 0, Math.min(57 * hdScale, pixelWidth), pixelHeight, w, 0, pixelWidth);
        } else {
            for (int stripIndex = 0; stripIndex < stripCache.length; stripIndex++) {
                int x0 = (stripIndex >= height ? Tile.toScreenX(stripIndex - height + 1, -height + 1) : Tile.toScreenX(0, -stripIndex)) * hdScale;
                int w0 = 30;
                if (stripIndex < height - 1) {
                    w0 = 28;
                } else if (stripIndex == stripCache.length - 1) {
                    w0 = 57;
                }
                w0 = Math.min(w0 * hdScale, pixelWidth - x0);
                BufferedImage stripImage = stripCache[stripIndex].image;
                stripImage.setRGB(0, 0, w0, stripImage.getHeight(), w, x0 + pixelWidth * (stripCache[stripIndex].yOffset * hdScale), pixelWidth);
            }
        }
    }
    /**
     * Apply the alpha and light map info on the base image.
     */
    private void applyLightMap() {
        int[] w = WORK.get()[0];
        if (w.length < image.length) {
            w = new int[image.length];
            WORK.get()[0] = w;
        }
        if (alpha < LIGHT_THRESHOLD) {
            for (int i = 0; i < image.length; i++) {
                w[i] = ImageUtils.withAlphaNight(image[i], alpha, LIGHT_THRESHOLD);
            }
        } else {
            for (int i = 0; i < image.length; i++) {
                w[i] = withAlphaDay(image[i]);
            }
        }
        if (lightMap != null && alpha <= LIGHT_THRESHOLD) {
            for (int i = 0; i < lightMap.length; i += 2) {
                w[lightMap[i]] = addLight(w[lightMap[i]], lightMap[i + 1]);
            }
        }
    }
    /**
     * @return returns a full, uncached, lighed image of this tile.
     */
    public BufferedImage getFullImage() {
        int[] w = WORK.get()[0];
        BufferedImage result = new BufferedImage(pixelWidth, pixelHeight, BufferedImage.TYPE_INT_ARGB);
        computeImageWithLights();
        w = WORK.get()[0];
        result.setRGB(0, 0, pixelWidth, pixelHeight, w, 0, pixelWidth);
        return result;
    }

    /**
     * Calculates the height of the transparent pixels that can be vertically trimmed from an image strip to ease
     * rendering. The upper trimmed are is saved as the Y offset of the image strip.
     * @param x0 the starting X offset in the original image rbg array
     * @param stripWidth the width of the strip
     * @param strip the strip object
     * @return height of the total trimmed area in physical pixels
     * */
    int getHeightOfTrimmedArea(int x0, int stripWidth, ImageStrip strip) {
        int pyOffset = 0;
        outer1:
        for (int y = 0; y < pixelHeight; y++) {
            for (int x = x0; x < x0 + stripWidth; x++) {
                if ((image[y * pixelWidth + x] & 0xFF000000) != 0) {
                    pyOffset = (y == 0 ? 0 : y - 1);
                    break outer1;
                }
            }
        }
        // Align physical Y offset down to a multiple of hdScale so logical yOffset is exact
        pyOffset = (pyOffset / hdScale) * hdScale;
        strip.yOffset = pyOffset / hdScale;
        int trimmedHeight = 0;
        outer1:
        for (int y = pixelHeight - 1; y >= 0; y--) {
            for (int x = x0; x < x0 + stripWidth; x++) {
                if ((image[y * pixelWidth + x] & 0xFF000000) != 0) {
                    trimmedHeight = (y == pixelHeight ? 0 : pixelHeight - y - 1);
                    break outer1;
                }
            }
        }
        int ph = Math.max(hdScale, pixelHeight - pyOffset - trimmedHeight);
        return Math.min(pixelHeight - pyOffset, ph);
    }

    /** Allocate image memory for the strip cache. */
    private void prepareStripCache() {
        // compute strips and trim transparent areas
        if (stripCache.length == 1) {
            stripCache[0] = new ImageStrip();
            stripCache[0].yOffset = 0;
            int pw = Math.min(57 * hdScale, pixelWidth);
            stripCache[0].logicalWidth = Math.max(1, pw / hdScale);
            stripCache[0].logicalHeight = imageHeight;
            stripCache[0].image = createImage(pw, pixelHeight);
            stripCache[0].image.setAccelerationPriority(1.0f);
        } else {
            for (int stripIndex = 0; stripIndex < stripCache.length; stripIndex++) {
                int x0 = (stripIndex >= height ? Tile.toScreenX(stripIndex - height + 1, -height + 1) : Tile.toScreenX(0, -stripIndex)) * hdScale;
                int w0 = 30;
                if (stripIndex < height - 1) {
                    w0 = 28;
                } else if (stripIndex == stripCache.length - 1) {
                    w0 = 57;
                }
                w0 = Math.min(w0 * hdScale, pixelWidth - x0);
                stripCache[stripIndex] = new ImageStrip();
                int ph = getHeightOfTrimmedArea(x0, w0, stripCache[stripIndex]);
                stripCache[stripIndex].logicalWidth = Math.max(1, w0 / hdScale);
                stripCache[stripIndex].logicalHeight = Math.max(1, (ph + hdScale - 1) / hdScale);
                stripCache[stripIndex].image = createImage(w0, ph);
                stripCache[stripIndex].image.setAccelerationPriority(1.0f);
            }
        }
    }
    /**
     * Create a compatible, translucent image.
     * @param w the width
     * @param h the height
     * @return the image
     */
    BufferedImage createImage(int w, int h) {
        return GraphicsEnvironment.getLocalGraphicsEnvironment()
                .getDefaultScreenDevice().getDefaultConfiguration()
                .createCompatibleImage(
                    w,
                    h,
                    Transparency.TRANSLUCENT);
    }
    /**
     * Apply the alpha value to the supplied color.

     * @param c the input color
     * @return the output color
     */
    protected int withAlphaDay(int c) {
        if ((c & 0xFF000000) == 0) {
            return c;
        }
        return 0xFF000000
        | (((int)((c & 0xFF0000) * alpha)) & 0xFF0000)
        | (((int)((c & 0xFF00) * alpha)) & 0xFF00)
        | (((int)((c & 0xFF) * alpha)) & 0xFF)
    ;
    }
    /**
     * Converts the tile coordinates to pixel coordinates, X component.
     * @param x the X tile coordinate
     * @param y the Y tile coordinate
     * @return the screen coordinate
     */
    public static int toScreenX(int x, int y) {
        return x * 30 - y * 28;
    }
    /**
     * Converts the tile coordinates to pixel coordinates, Y component.
     * @param x the X tile coordinate
     * @param y the Y tile coordinate
     * @return the screen Y coordinate
     */
    public static int toScreenY(int x, int y) {
        return -12 * x - 15 * y;
    }
    /**
     * Converts the tile coordinates to pixel coordinates, X component.
     * @param x the X tile coordinate
     * @param y the Y tile coordinate
     * @return the screen coordinate
     */
    public static double toScreenX(double x, double y) {
        return x * 30 - y * 28;
    }
    /**
     * Converts the tile coordinates to pixel coordinates, Y component.
     * @param x the X tile coordinate
     * @param y the Y tile coordinate
     * @return the screen Y coordinate
     */
    public static double toScreenY(double x, double y) {
        return -12 * x - 15 * y;
    }
    /**
     * Converts the tile coordinates to pixel coordinates on the radar map, X component.
     * @param x the X tile coordinate
     * @param y the Y tile coordinate
     * @return the screen coordinate
     */
    public static int toRadarX(int x, int y) {
        return x * 28 - y * 28;
    }
    /**
     * Converts the tile coordinates to pixel coordinates on the radar map, Y component.
     * @param x the X tile coordinate
     * @param y the Y tile coordinate
     * @return the screen Y coordinate
     */
    public static int toRadarY(int x, int y) {
        return -12 * x - 12 * y;
    }
    /**
     * Converts the tile coordinates to pixel coordinates on the radar map, X component.
     * @param x the X tile coordinate
     * @param y the Y tile coordinate
     * @return the screen coordinate
     */
    public static double toRadarX(double x, double y) {
        return x * 28 - y * 28;
    }
    /**
     * Converts the tile coordinates to pixel coordinates on the radar map, Y component.
     * @param x the X tile coordinate
     * @param y the Y tile coordinate
     * @return the screen Y coordinate
     */
    public static double toRadarY(double x, double y) {
        return -12 * x - 12 * y;
    }
    /**
     * Converts the screen coordinates to tile coordinates, X component.
     * @param x the X screen coordinate
     * @param y the Y screen coordinate
     * @return the tile X coordinate
     */
    public static float toTileX(int x, int y) {
        return (x + toTileY(x, y) * 28) / 30f;
    }
    /**
     * Converts the screen coordinates to tile coordinates, Y component.
     * @param x the screen X coordinate
     * @param y the screen Y coordinate
     * @return the tile Y coordinate
     */
    public static float toTileY(int x, int y) {
        return -(30 * y + 12 * x) / 786f;
    }

    /**
     * An object for individual strips and their Y offsets if the strip is trimmed vertically.
     */
    public static class ImageStrip {
        /** Y offset of the strip where the original image would begin if the strip created from it is trimmed vertically. */
        public int yOffset;
        /** Logical (1x) width of this strip. */
        public int logicalWidth;
        /** Logical (1x) height of this strip. */
        public int logicalHeight;
        /** Strip image. */
        public BufferedImage image;

    }
}
