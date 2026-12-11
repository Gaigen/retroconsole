package com.retroconsole.client;

import com.retroconsole.style.ScreenDesign;
import com.retroconsole.style.ScreenMount;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CrtShellTest {
    @Test
    void glassAndFrameMeetAtTheContractApertureOncePerWall() {
        for (int[] grid : new int[][] {{1, 1}, {2, 2}, {3, 2}, {1, 4}}) {
            int w = grid[0], h = grid[1];
            var aperture = ScreenShell.aperture(ScreenDesign.CABINET, w, h);
            assertEquals(new ScreenShell.Aperture(1.5f, 2.5f, 16 * w - 1.5f, 16 * h - 1.5f, .5f), aperture);
            for (ScreenMount mount : ScreenMount.values()) verifyWall(w, h, mount, aperture);
        }
    }

    private void verifyWall(int w, int h, ScreenMount mount, ScreenShell.Aperture aperture) {
        float glassArea = 0;
        int lamps = 0;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                for (var box : ScreenShell.boxes(ScreenDesign.CABINET, mount, w, h, x, y)) {
                    float left = box.x0() + 16 * x, right = box.x1() + 16 * x;
                    float bottom = box.y0() + 16 * y, top = box.y1() + 16 * y;
                    boolean overlapsPicture = right > aperture.left() && left < aperture.right()
                            && top > aperture.bottom() && bottom < aperture.top();
                    if (overlapsPicture) assertTrue(box.z0() > aperture.videoZ() + mount.shift(ScreenDesign.CABINET),
                            "Video must be in front of every face inside the opening");
                    if (box.mat() == ScreenShell.Mat.GLASS) {
                        assertTrue(left >= aperture.left() && right <= aperture.right());
                        assertTrue(bottom >= aperture.bottom() && top <= aperture.top());
                        glassArea += (right - left) * (top - bottom);
                    }
                    if (box.mat() == ScreenShell.Mat.AMBER) lamps++;
                }
            }
        }
        assertEquals(1, lamps);
        assertEquals((aperture.right() - aperture.left()) * (aperture.top() - aperture.bottom()), glassArea);
    }
}
