#!/usr/bin/env python3
"""
Generate a vector (exact-scale) A4 ChArUco calibration PDF + corner ArUco markers.

  pip install opencv-contrib-python reportlab numpy
  python make_charuco_a4.py

Output: charuco_a4.pdf  (page 1: ChArUco board, page 2: four ArUco markers)
        board_params.json (the exact numbers to use in your OpenCV code)

PRINT AT 100% / "Actual size" (no "fit to page"). Check the 100 mm scale bar with calipers.
Then caliper a few squares and use the MEASURED square size in your calibration code.
"""
import json
import cv2
import numpy as np
from reportlab.lib.pagesizes import A4
from reportlab.pdfgen import canvas

# ---- parameters (mm) -------------------------------------------------------
SQUARES_X, SQUARES_Y = 7, 10
SQUARE_MM = 24.0
MARKER_MM = 18.0
DICT_NAME = "DICT_4X4_50"
CORNER_IDS = [40, 41, 42, 43]     # not used by the 7x10 board (ids 0-34)
CORNER_MARKER_MM = 40.0
CORNER_QUIET_MM = 10.0
OUT_PDF = "charuco_a4.pdf"
# ---------------------------------------------------------------------------

MM = 72.0 / 25.4   # reportlab points per mm
PAGE_W_MM, PAGE_H_MM = 210.0, 297.0

dictionary = cv2.aruco.getPredefinedDictionary(getattr(cv2.aruco, DICT_NAME))
board = cv2.aruco.CharucoBoard((SQUARES_X, SQUARES_Y), SQUARE_MM, MARKER_MM, dictionary)
BOARD_W = SQUARES_X * SQUARE_MM
BOARD_H = SQUARES_Y * SQUARE_MM


def marker_cells(marker_id):
    """Return the (bits+2)x(bits+2) boolean matrix of a marker (True = black)."""
    bits = dictionary.markerSize
    img = cv2.aruco.generateImageMarker(dictionary, marker_id, bits + 2)
    return img < 128


def charuco_rects():
    """Black rectangles (x, y, w, h) in board mm, origin top-left, y down."""
    # Reference raster straight from OpenCV so the vector layout is guaranteed to match.
    px = 20  # pixels per mm for the reference render
    ref = board.generateImage((int(BOARD_W * px), int(BOARD_H * px)), marginSize=0, borderBits=1)
    rects = []
    # chessboard squares
    for r in range(SQUARES_Y):
        for c in range(SQUARES_X):
            # sample near the square's top-left corner (markers keep 3 mm clear of the edge)
            x = int((c * SQUARE_MM + 0.8) * px)
            y = int((r * SQUARE_MM + 0.8) * px)
            if ref[y, x] < 128:
                rects.append((c * SQUARE_MM, r * SQUARE_MM, SQUARE_MM, SQUARE_MM))
    # markers: found via the board's object points
    obj = board.getObjPoints()
    ids = board.getIds().flatten()
    # objPoints use y with origin at the board's bottom-left in some versions: auto-detect
    all_pts = np.concatenate([np.asarray(o).reshape(-1, 3) for o in obj])
    ymax = all_pts[:, 1].max()
    flip_y = ymax > BOARD_H - SQUARE_MM * 0.5 and all_pts[:, 1].min() < SQUARE_MM  # spans both ends
    for pts, mid in zip(obj, ids):
        pts = np.asarray(pts).reshape(4, 3)
        x0 = pts[:, 0].min()
        y_top = pts[:, 1].min()
        cells = marker_cells(int(mid))
        n = cells.shape[0]
        cell = MARKER_MM / n
        # y direction is validated below against the reference raster
        for i in range(n):
            for j in range(n):
                if cells[i, j]:
                    rects.append((x0 + j * cell, y_top + i * cell, cell, cell))
    return rects, ref


def rasterise(rects, px=20):
    img = np.full((int(BOARD_H * px), int(BOARD_W * px)), 255, np.uint8)
    for (x, y, w, h) in rects:
        x0, y0 = int(round(x * px)), int(round(y * px))
        x1, y1 = int(round((x + w) * px)), int(round((y + h) * px))
        img[y0:y1, x0:x1] = 0
    return img


def verify_layout(rects, ref):
    mine = rasterise(rects)
    diff = (mine < 128) != (ref < 128)
    frac = diff.mean()
    return frac


def build_rects_checked():
    rects, ref = charuco_rects()
    frac = verify_layout(rects, ref)
    if frac > 0.002:
        # try mirrored y for marker placement (object points origin differs between versions)
        # rebuild markers with y flipped inside the board
        sq = [r for r in rects if abs(r[2] - SQUARE_MM) < 1e-6 and abs(r[3] - SQUARE_MM) < 1e-6]
        mk = [r for r in rects if r not in sq]
        flipped = [(x, BOARD_H - y - h, w, h) for (x, y, w, h) in mk]
        # flipping the marker y positions also flips the bit pattern vertically; undo that
        rects2 = sq + flipped
        frac2 = verify_layout(rects2, ref)
        if frac2 < frac:
            rects, frac = rects2, frac2
    if frac > 0.002:
        raise SystemExit(f"layout mismatch vs OpenCV reference: {frac:.4%} of pixels differ")
    return rects, frac


def draw_scale_bar(c, x_mm, y_mm, length_mm=100.0, label=None):
    c.setLineWidth(0.3)
    c.setStrokeGray(0)
    c.line(x_mm * MM, y_mm * MM, (x_mm + length_mm) * MM, y_mm * MM)
    for i in range(int(length_mm / 10) + 1):
        h = 3.0 if i % 5 == 0 else 1.8
        xx = (x_mm + i * 10) * MM
        c.line(xx, y_mm * MM, xx, (y_mm + h) * MM)
    c.setFont("Helvetica", 6)
    c.drawString(x_mm * MM, (y_mm - 3.2) * MM, label or f"{length_mm:.0f} mm - measure this with calipers/ruler (must read {length_mm:.0f} mm)")


def page_board(c, rects):
    x0 = (PAGE_W_MM - BOARD_W) / 2
    y0_top = (PAGE_H_MM - BOARD_H) / 2   # distance from page top to board top (mm)
    c.setFillGray(0)
    for (x, y, w, h) in rects:
        # board y is top-down; reportlab is bottom-up
        px_ = (x0 + x) * MM
        py_ = (PAGE_H_MM - (y0_top + y + h)) * MM
        c.rect(px_, py_, w * MM, h * MM, stroke=0, fill=1)
    c.setFillGray(0)
    c.setFont("Helvetica", 7)
    c.drawString(x0 * MM, (PAGE_H_MM - y0_top + 3.5) * MM,
                 f"ChArUco {SQUARES_X}x{SQUARES_Y}  {DICT_NAME}  square {SQUARE_MM:g} mm  marker {MARKER_MM:g} mm  "
                 f"board {BOARD_W:g}x{BOARD_H:g} mm  - PRINT AT 100% (actual size)")
    # scale bars in the bottom margin
    draw_scale_bar(c, x0, y0_top - 12 if y0_top > 15 else 8, 100.0)


def page_markers(c):
    c.setFont("Helvetica", 8)
    c.drawString(15 * MM, (PAGE_H_MM - 12) * MM,
                 f"ArUco {DICT_NAME} corner markers ids {CORNER_IDS}, {CORNER_MARKER_MM:g} mm black square. "
                 f"PRINT AT 100%. Cut along the grey lines.")
    tile = CORNER_MARKER_MM + 2 * CORNER_QUIET_MM
    gx0 = (PAGE_W_MM - 2 * tile) / 2
    gy0 = 30.0
    for k, mid in enumerate(CORNER_IDS):
        col, row = k % 2, k // 2
        tx = gx0 + col * tile
        ty = gy0 + row * tile    # from page top
        # cut guides
        c.setStrokeGray(0.7)
        c.setLineWidth(0.3)
        c.setDash(2, 2)
        c.rect(tx * MM, (PAGE_H_MM - ty - tile) * MM, tile * MM, tile * MM, stroke=1, fill=0)
        c.setDash()
        cells = marker_cells(mid)
        n = cells.shape[0]
        cell = CORNER_MARKER_MM / n
        mx = tx + CORNER_QUIET_MM
        my = ty + CORNER_QUIET_MM
        c.setFillGray(0)
        for i in range(n):
            for j in range(n):
                if cells[i, j]:
                    c.rect((mx + j * cell) * MM, (PAGE_H_MM - (my + (i + 1) * cell)) * MM,
                           cell * MM, cell * MM, stroke=0, fill=1)
        c.setFont("Helvetica", 7)
        c.drawString((tx + 2) * MM, (PAGE_H_MM - ty - tile + 2) * MM, f"id {mid}")
    draw_scale_bar(c, 15, 20, 100.0)


def main():
    rects, frac = build_rects_checked()
    c = canvas.Canvas(OUT_PDF, pagesize=A4)
    c.setTitle("ChArUco A4 calibration board")
    page_board(c, rects)
    c.showPage()
    page_markers(c)
    c.showPage()
    c.save()
    params = {
        "dictionary": DICT_NAME,
        "squares_x": SQUARES_X,
        "squares_y": SQUARES_Y,
        "square_length_mm": SQUARE_MM,
        "marker_length_mm": MARKER_MM,
        "board_size_mm": [BOARD_W, BOARD_H],
        "corner_marker_ids": CORNER_IDS,
        "corner_marker_size_mm": CORNER_MARKER_MM,
        "note": "Replace square/marker length with calipered values after printing. Marker length scales with square length (ratio 0.75).",
        "layout_check_pixel_mismatch_vs_opencv": float(frac),
    }
    with open("board_params.json", "w") as f:
        json.dump(params, f, indent=2)
    print(f"wrote {OUT_PDF}; layout mismatch vs OpenCV reference = {frac:.5%}")


if __name__ == "__main__":
    main()
