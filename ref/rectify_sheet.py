#!/usr/bin/env python3
"""
Warp a photo of the marker sheet (marker_sheet_a4.pdf) to a true top-down, scaled image.

  python rectify_sheet.py photo.jpg out.png [--ppm 10] [--calib calib.npz]

--calib : optional .npz with camera_matrix and dist_coeffs (from your ChArUco calibration);
          if given, the photo is undistorted first.
--ppm   : output pixels per mm (default 10 -> 0.1 mm/px). Output covers the whole A4 sheet
          (210 x 297 mm). Coordinates in out.png: pixel = sheet_mm * ppm.

Scale is exact ONLY for the sheet plane. Features higher above the sheet appear larger.
"""
import argparse
import json
import cv2
import numpy as np


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("photo")
    ap.add_argument("out")
    ap.add_argument("--ppm", type=float, default=10.0)
    ap.add_argument("--calib")
    ap.add_argument("--params", default="marker_sheet_params.json")
    a = ap.parse_args()

    P = json.load(open(a.params))
    img = cv2.imread(a.photo)
    if img is None:
        raise SystemExit(f"cannot read {a.photo}")
    if a.calib:
        d = np.load(a.calib)
        K, dist = d["camera_matrix"], d["dist_coeffs"]
        img = cv2.undistort(img, K, dist)

    dic = cv2.aruco.getPredefinedDictionary(getattr(cv2.aruco, P["dictionary"]))
    det = cv2.aruco.ArucoDetector(dic, cv2.aruco.DetectorParameters())
    corners, ids, _ = det.detectMarkers(img)
    if ids is None:
        raise SystemExit("no markers found")
    found = {int(i): c.reshape(4, 2) for i, c in zip(ids.flatten(), corners)}
    need = [int(k) for k in P["markers"]]
    missing = [m for m in need if m not in found]
    if missing:
        raise SystemExit(f"markers not found: {missing} (found {sorted(found)})")

    src, dst = [], []
    for m in need:
        src.append(found[m])
        dst.append(np.array(P["markers"][str(m)], dtype=np.float64) * a.ppm)
    src = np.concatenate(src).astype(np.float64)
    dst = np.concatenate(dst).astype(np.float64)
    H, _ = cv2.findHomography(src, dst, 0)   # least squares over all 16 points
    W, Hh = int(round(P["page_mm"][0] * a.ppm)), int(round(P["page_mm"][1] * a.ppm))
    out = cv2.warpPerspective(img, H, (W, Hh), flags=cv2.INTER_LINEAR, borderValue=(255, 255, 255))
    cv2.imwrite(a.out, out)

    # reprojection residual of the 16 marker corners, in mm
    proj = cv2.perspectiveTransform(src.reshape(-1, 1, 2), H).reshape(-1, 2)
    res_mm = np.linalg.norm(proj - dst, axis=1) / a.ppm
    print(f"wrote {a.out}  ({W}x{Hh} px at {a.ppm} px/mm)")
    print(f"marker-corner residual: mean {res_mm.mean():.3f} mm, max {res_mm.max():.3f} mm")


if __name__ == "__main__":
    main()
