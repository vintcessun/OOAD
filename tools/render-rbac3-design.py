#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
RBAC3 代码锚定设计图生成与几何规范自检脚本 (SVG + 高清 PNG 双输出)

严格遵循 `.agents/skills/uml-class-sequence-diagrams/SKILL.md`：
1. 源码符号核对：自动校验图中引用的全部 Java 类、枚举常量与方法在 `rbac-center/src/main/java` 中真实存在；
2. 类图规则：Service 协作图以目标 Service 为几何与视觉中心；三分区类框；实现为空心三角虚线指向 «interface»；
   依赖为无文字虚线开放箭头；关联为实线开放箭头且 role name 靠近目标端并与 multiplicity 分置连线两侧；
   强制执行 `assert_no_overlap()`、`assert_edges_clear_of_boxes()` 与 `assert_text_fits_boxes()`；
3. 顺序图规则：最左侧 `caller: 调用者`；普通对象单行 `obj: ClassName`，静态调用 `«MetaClass» / : ClassName`；
   同步调用按序编号且实线实心箭头精准落在被调方独立短执行条顶边来向端点；回复/异常虚线开放箭头不编号且连接执行条边缘；
   `alt`/`opt` 片段置于底层且强制校核不切割任何执行条；
4. 状态机规则：仅绘制源码真实存在生命周期状态的对象（`AccountStatus`、`RoleStatus`、约束 `status`、`SessionStatus`），
   初始边无事件/守卫，守卫条件不重复源状态，可逆启停不虚构伪终态。
"""

from __future__ import annotations

import argparse
import html
import math
import os
import sys
from dataclasses import dataclass, field
from pathlib import Path
from typing import Dict, List, Optional, Sequence, Tuple

try:
    from PIL import Image, ImageDraw, ImageFont
except ImportError:
    Image = None  # type: ignore
    ImageDraw = None  # type: ignore
    ImageFont = None  # type: ignore

REPO_ROOT = Path(__file__).resolve().parents[1]
JAVA_MAIN_ROOT = REPO_ROOT / "rbac-center" / "src" / "main" / "java" / "com" / "xmu" / "rbac3"
OUTPUT_DIR = REPO_ROOT / "docs" / "rbac3" / "diagrams"

EXPECTED_DIAGRAMS = [
    "package-architecture-rbac3",
    "package-paradigms-rbac3",
    "domain-model-rbac3",
    "derivation-chain-rbac3",
    "state-machines-rbac3",
    "class-ocp-constraint-engine",
    "class-hierarchy-structured",
    "seq-hierarchy-structured",
    "seq-grant-structured",
    "class-hierarchy-ddd",
    "seq-hierarchy-ddd",
    "seq-grant-ddd",
    "class-hierarchy-fullpower",
    "seq-hierarchy-fullpower",
    "seq-grant-fullpower",
    "class-reactive-fullpower",
    "seq-reactive-vs-mvc",
    "seq-course-integration-audit",
    "database-er-rbac3",
]

# ---------------------------------------------------------------------------
# 1. 源码符号真实性核对
# ---------------------------------------------------------------------------

CODE_ANCHORS: List[Tuple[str, Sequence[str]]] = [
    ("service/shared/model/AccountStatus.java", ["enum AccountStatus", "ACTIVE", "DISABLED", "SUSPENDED", "DELETED"]),
    ("service/shared/model/RoleStatus.java", ["enum RoleStatus", "ENABLED", "DISABLED"]),
    ("service/shared/model/SessionStatus.java", ["enum SessionStatus", "ACTIVE", "REVOKED"]),
    ("service/port/role/RoleHierarchyGrantUseCase.java", ["interface RoleHierarchyGrantUseCase", "addRoleInheritance", "removeRoleInheritance", "replaceRoleSystemGrants"]),
    ("service/port/constraint/ConstraintRuleEngine.java", ["interface ConstraintRuleEngine", "validateRuleDefinition", "evaluateRules"]),
    ("service/port/constraint/Rbac2ConstraintContracts.java", ["record ConstraintKey", "interface ConstraintEvaluator", "supportedKey", "validateDefinition", "evaluate"]),
    ("service/shared/constraint/ConstraintEvaluatorRegistry.java", ["class ConstraintEvaluatorRegistry", "evaluatorsByKey", "getRequired", "evaluateRules"]),
    ("service/shared/constraint/UserRoleConstraintEvaluators.java", ["RoleHolderCountEvaluator", "UserRoleCountEvaluator", "SessionRoleCountEvaluator", "SsdMutualExclusionEvaluator", "DsdMutualExclusionEvaluator", "StaticCoOccurrenceEvaluator", "DynamicCoOccurrenceEvaluator"]),
    ("service/shared/constraint/RolePermissionConstraintEvaluators.java", ["RolePermissionCountEvaluator", "PermissionRoleCountEvaluator", "UiMutualExclusionEvaluator", "UiCoOccurrenceEvaluator"]),
    ("service/shared/role/RbacDerivationAlgorithms.java", ["class RbacDerivationAlgorithms", "wouldCreateCycle", "computeAffectedSelfAndAncestors"]),
    ("service/shared/role/RoleGrantVersionTagCalculator.java", ["class RoleGrantVersionTagCalculator", "computeStrongVersionTag"]),
    ("service/shared/policy/OperatorPrivilegeCeilingPolicy.java", ["class OperatorPrivilegeCeilingPolicy", "assertRootDepartmentOperator", "assertSuperAdminForBuiltinRole", "assertHierarchyDeltaWithinOperatorCeiling", "assertDeltaUiWithinOperatorCeiling"]),
    ("service/shared/policy/RoleInheritanceExclusionPolicy.java", ["class RoleInheritanceExclusionPolicy", "shortestPaths", "mutualExclusionHits"]),
    ("service/shared/policy/StaticConstraintCompliancePolicy.java", ["class StaticConstraintCompliancePolicy", "assertAllEnabledSystemsCompliant"]),
    ("service/shared/policy/SessionAuthorizationPolicy.java", ["class SessionAuthorizationPolicy", "deriveSessionSnapshot"]),
    ("service/shared/policy/AuthorizationSimulationPolicy.java", ["class AuthorizationSimulationPolicy"]),
    ("service/structured/StructuredRoleHierarchyGrantService.java", ["class StructuredRoleHierarchyGrantService", "addRoleInheritance", "removeRoleInheritance", "replaceRoleSystemGrants"]),
    ("service/ddd/application/DddRoleHierarchyService.java", ["class DddRoleHierarchyService", "addRoleInheritance", "removeRoleInheritance", "replaceRoleSystemGrants"]),
    ("service/ddd/domain/RoleHierarchyGraph.java", ["class RoleHierarchyGraph", "record DomainRoleNode", "failFastRejectSelfLoopOnAdd", "addEdge", "snapshotAdjacency"]),
    ("service/ddd/domain/RoleSystemGrantAggregate.java", ["class RoleSystemGrantAggregate", "strongEtag", "replaceDirectGrants"]),
    ("service/ddd/domain/DddRoleHierarchyRepository.java", ["interface DddRoleHierarchyRepository", "acquireGlobalGraphLock", "loadGlobalGraph", "persistAddedEdgeAndBumpAncestors", "loadRoleSystemGrantForUpdate", "saveReplacedRoleSystemGrants"]),
    ("service/fullpower/application/FullPowerRoleHierarchyService.java", ["class FullPowerRoleHierarchyService", "addRoleInheritance", "removeRoleInheritance", "replaceRoleSystemGrants"]),
    ("service/fullpower/application/FullPowerRoleCatalogService.java", ["class FullPowerRoleCatalogService", "loadLockedHierarchy", "loadRoleForSystemGrantUpdate", "loadRoleForUpdate", "toGrantViewResult"]),
    ("service/fullpower/domain/FullPowerRoleHierarchy.java", ["class FullPowerRoleHierarchy", "reattachCollaborators", "addInheritanceEdge", "removeInheritanceEdge"]),
    ("service/fullpower/domain/FullPowerRole.java", ["class FullPowerRole", "reattachCollaborators", "replaceSystemUiGrants"]),
    ("service/fullpower/domain/FullPowerRoleCollaborators.java", ["record FullPowerRoleCollaborators", "persistencePort", "complianceGateway"]),
    ("service/fullpower/domain/FullPowerRolePersistencePort.java", ["interface FullPowerRolePersistencePort", "insertHierarchyEdgeAndBumpAncestors", "deleteHierarchyEdgeAndBumpAncestors", "resolveSystemId", "loadRoleDirectUiIds", "loadSystemUiTree", "saveRoleDirectGrantsWithHmacAndBumpAncestors"]),
    ("service/fullpower/domain/FullPowerComplianceGateway.java", ["interface FullPowerComplianceGateway", "assertDeltaUiWithinCeiling", "assertHierarchyDeltaWithinCeiling", "assertAllSystemsStaticAndRolePermCompliant"]),
    ("service/port/auth/IdentitySessionUseCase.java", ["interface IdentitySessionUseCase", "checkCurrentApiPermission"]),
    ("api/auth/ExternalAuthAndDirectoryController.java", ["class ExternalAuthAndDirectoryController", "checkCurrentApiPermission"]),
    ("service/fullpower/domain/FullPowerUserAccount.java", ["class FullPowerUserAccount", "reattachCollaborators"]),
    ("service/fullpower/domain/FullPowerUserSession.java", ["class FullPowerUserSession", "isApiOperationAllowed", "mergedEffectivePermissions"]),
    ("api/reactive/FullPowerReactiveRouterConfig.java", ["class FullPowerReactiveRouterConfig", "fullPowerHighFrequencyReadRouter"]),
    ("api/reactive/FullPowerReactiveQueryHandler.java", ["class FullPowerReactiveQueryHandler", "handleCheckApiPermission", "handleCurrentIdentity"]),
    ("service/fullpower/reactive/FullPowerReactiveSessionPort.java", ["interface FullPowerReactiveSessionPort", "currentAuthenticatedSessionReactive", "loadFullPowerSessionReactive"]),
    ("service/fullpower/reactive/FullPowerReactiveQueryService.java", ["class FullPowerReactiveQueryService", "checkCurrentApiPermissionReactive", "getCurrentIdentityReactive"]),
    ("infrastructure/security/ReactiveSessionAuthzResolver.java", ["class ReactiveSessionAuthzResolver", "authenticateReactive", "currentAuthenticatedSessionReactive", "loadFullPowerSessionReactive"]),
    ("infrastructure/security/ScopedSessionAuthzResolver.java", ["class ScopedSessionAuthzResolver", "loadOrComputeSessionSnapshot"]),
    ("infrastructure/integration/CourseIntegrationProxyFilter.java", ["class CourseIntegrationProxyFilter", "doFilterInternal"]),
    ("service/port/log/AuditLogPort.java", ["interface AuditLogPort", "writeExternalAuditIdempotent", "queryAuditLogs"]),
    ("infrastructure/persistence/adapter/shared/TransactionalAuditPersistenceSupport.java", ["class TransactionalAuditPersistenceSupport", "writeExternalAuditIdempotent", "queryAuditLogs"]),
    ("api/common/DataResourceExceptionDiagnostics.java", ["class DataResourceExceptionDiagnostics", "AUTHORIZATION_STATE_UNAVAILABLE"]),
    ("service/port/governance/SessionProfileUseCase.java", ["interface SessionProfileUseCase", "getCurrentSessionProfile"]),
    ("service/port/governance/SystemResourceGovernanceUseCase.java", ["interface SystemResourceGovernanceUseCase", "previewSystemManifest", "syncSystemManifest"]),
    ("service/port/governance/DepartmentUserGovernanceUseCase.java", ["interface DepartmentUserGovernanceUseCase", "assignUserDirectRole", "replaceUserDirectRoles"]),
    ("service/port/governance/RoleConstraintGovernanceUseCase.java", ["interface RoleConstraintGovernanceUseCase", "getRoleProvenanceDetails", "updateConstraintRule"]),
    ("service/governance/DepartmentUserGovernanceService.java", ["class DepartmentUserGovernanceService", "assignUserDirectRole", "replaceUserDirectRoles", "lockAffectedRoleHolderCountTargets"]),
    ("service/governance/SystemResourceGovernanceService.java", ["class SystemResourceGovernanceService", "previewSystemManifest", "syncSystemManifest"]),
    ("infrastructure/persistence/adapter/governance/JpaDepartmentUserGovernanceAdapter.java", ["class JpaDepartmentUserGovernanceAdapter", "lockAndVerifyUserById", "lockRolesInAscendingOrder"]),
    ("api/governance/DepartmentUserGovernanceController.java", ["class DepartmentUserGovernanceController", "searchUsers", "replaceUserDirectRoles"]),
]


def verify_java_code_anchors() -> None:
    for rel_path, symbols in CODE_ANCHORS:
        fpath = JAVA_MAIN_ROOT / rel_path
        if not fpath.is_file():
            raise AssertionError(f"[CodeAnchor] 缺失源码文件: {fpath}")
        content = fpath.read_text(encoding="utf-8")
        for sym in symbols:
            if sym not in content:
                raise AssertionError(f"[CodeAnchor] 文件 {rel_path} 中未找到符号 '{sym}'")


# ---------------------------------------------------------------------------
# 2. 字体度量与 SVG + 2x 超采样 PNG 双后端画布
# ---------------------------------------------------------------------------

FONT_CANDIDATES_REGULAR = [
    r"C:\Windows\Fonts\msyh.ttc",
    r"C:\Windows\Fonts\simhei.ttf",
    "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc",
    "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
]
FONT_CANDIDATES_BOLD = [
    r"C:\Windows\Fonts\msyhbd.ttc",
    r"C:\Windows\Fonts\simhei.ttf",
    "/usr/share/fonts/opentype/noto/NotoSansCJK-Bold.ttc",
    "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf",
]
FONT_CANDIDATES_MONO = [
    r"C:\Windows\Fonts\msyh.ttc",
    r"C:\Windows\Fonts\simhei.ttf",
    "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc",
    "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
]

_FONT_CACHE: Dict[Tuple[str, int], object] = {}


def _pick_font_path(candidates: Sequence[str]) -> Optional[str]:
    for p in candidates:
        if os.path.exists(p):
            return p
    return None


def get_pil_font(style: str, px_size: int):
    if ImageFont is None:
        return None
    key = (style, px_size)
    if key in _FONT_CACHE:
        return _FONT_CACHE[key]
    candidates = (
        FONT_CANDIDATES_BOLD if style == "bold"
        else FONT_CANDIDATES_MONO if style == "mono"
        else FONT_CANDIDATES_REGULAR
    )
    path = _pick_font_path(candidates)
    font = ImageFont.truetype(path, px_size) if path else ImageFont.load_default()
    _FONT_CACHE[key] = font
    return font


def estimate_text_width(text: str, size: int = 12, style: str = "regular") -> float:
    font = get_pil_font("regular" if style == "mono" else style, size)
    # 若存在中文字且使用 consola，回退用 regular 度量避免低估中文宽度
    has_cjk = any(ord(ch) > 127 for ch in text)
    if font is not None and not (style == "mono" and has_cjk):
        try:
            bbox = font.getbbox(text)
            return float(bbox[2] - bbox[0])
        except Exception:
            pass
    w = 0.0
    for ch in text:
        w += size * (1.02 if ord(ch) > 127 else 0.58)
    if style == "bold":
        w *= 1.05
    return w


class DualCanvas:
    """同时生成标准矢量 SVG 与 2x 超采样抗锯齿 PNG 的确定性绘图画布。"""

    SCALE = 2

    def __init__(self, width: int, height: int, bg: str = "#FFFFFF") -> None:
        self.width = width
        self.height = height
        self.bg = bg
        self.svg_Under: List[str] = []
        self.svg_Main: List[str] = []
        self.svg_Over: List[str] = []
        self._ops: List[Tuple[str, str, tuple, dict]] = []

    def _layer_list(self, layer: str) -> List[str]:
        if layer == "under":
            return self.svg_Under
        if layer == "over":
            return self.svg_Over
        return self.svg_Main

    def rect(
        self,
        x: float,
        y: float,
        w: float,
        h: float,
        fill: str = "#FFFFFF",
        stroke: str = "#334155",
        stroke_width: float = 1.4,
        rx: float = 0.0,
        dashed: bool = False,
        opacity: float = 1.0,
        layer: str = "main",
    ) -> None:
        dash_attr = ' stroke-dasharray="6,4"' if dashed else ""
        op_attr = f' fill-opacity="{opacity}"' if opacity < 1.0 else ""
        rx_attr = f' rx="{rx}" ry="{rx}"' if rx > 0 else ""
        fill_attr = "none" if fill == "none" else fill
        self._layer_list(layer).append(
            f'<rect x="{x:.1f}" y="{y:.1f}" width="{w:.1f}" height="{h:.1f}"'
            f' fill="{fill_attr}" stroke="{stroke}" stroke-width="{stroke_width}"{rx_attr}{dash_attr}{op_attr}/>'
        )
        self._ops.append((layer, "rect", (x, y, w, h, fill, stroke, stroke_width, rx, dashed, opacity), {}))

    def line(
        self,
        x1: float,
        y1: float,
        x2: float,
        y2: float,
        stroke: str = "#334155",
        stroke_width: float = 1.4,
        dashed: bool = False,
        layer: str = "main",
    ) -> None:
        dash_attr = ' stroke-dasharray="6,4"' if dashed else ""
        self._layer_list(layer).append(
            f'<line x1="{x1:.1f}" y1="{y1:.1f}" x2="{x2:.1f}" y2="{y2:.1f}"'
            f' stroke="{stroke}" stroke-width="{stroke_width}"{dash_attr}/>'
        )
        self._ops.append((layer, "line", (x1, y1, x2, y2, stroke, stroke_width, dashed), {}))

    def polyline(
        self,
        pts: Sequence[Tuple[float, float]],
        stroke: str = "#334155",
        stroke_width: float = 1.4,
        dashed: bool = False,
        layer: str = "main",
    ) -> None:
        for i in range(len(pts) - 1):
            self.line(pts[i][0], pts[i][1], pts[i + 1][0], pts[i + 1][1], stroke, stroke_width, dashed, layer)

    def polygon(
        self,
        pts: Sequence[Tuple[float, float]],
        fill: str = "#FFFFFF",
        stroke: str = "#334155",
        stroke_width: float = 1.4,
        layer: str = "over",
    ) -> None:
        pts_str = " ".join(f"{p[0]:.1f},{p[1]:.1f}" for p in pts)
        self._layer_list(layer).append(
            f'<polygon points="{pts_str}" fill="{fill}" stroke="{stroke}" stroke-width="{stroke_width}"/>'
        )
        self._ops.append((layer, "polygon", (list(pts), fill, stroke, stroke_width), {}))

    def circle(
        self,
        cx: float,
        cy: float,
        r: float,
        fill: str = "#1E293B",
        stroke: str = "#1E293B",
        stroke_width: float = 1.5,
        layer: str = "main",
    ) -> None:
        fill_attr = "none" if fill == "none" else fill
        self._layer_list(layer).append(
            f'<circle cx="{cx:.1f}" cy="{cy:.1f}" r="{r:.1f}" fill="{fill_attr}" stroke="{stroke}" stroke-width="{stroke_width}"/>'
        )
        self._ops.append((layer, "circle", (cx, cy, r, fill, stroke, stroke_width), {}))

    def text(
        self,
        x: float,
        y: float,
        content: str,
        size: int = 12,
        fill: str = "#0F172A",
        style: str = "regular",
        anchor: str = "start",
        bg_halo: Optional[str] = None,
        layer: str = "over",
    ) -> None:
        tw = estimate_text_width(content, size, style)
        left_x = x - tw / 2.0 if anchor == "middle" else (x - tw if anchor == "end" else x)
        right_x = left_x + tw
        if left_x < 4.0 or right_x > self.width - 4.0:
            raise AssertionError(
                f"文本超出画布左右边界 (x=[{left_x:.1f}, {right_x:.1f}], width={self.width}): {content}"
            )
        if bg_halo:
            bx = left_x - 3.0
            self.rect(bx, y - 2, tw + 6, size + 5, fill=bg_halo, stroke="none", stroke_width=0, layer=layer)
        weight = "bold" if style == "bold" else "normal"
        fam = (
            "'Microsoft YaHei', 'Consolas', 'PingFang SC', sans-serif"
            if style == "mono"
            else "'Microsoft YaHei', 'PingFang SC', 'Noto Sans CJK SC', sans-serif"
        )
        svg_anchor = {"start": "start", "middle": "middle", "end": "end"}[anchor]
        baseline_y = y + size * 0.84
        self._layer_list(layer).append(
            f'<text x="{x:.1f}" y="{baseline_y:.1f}" font-family="{fam}" font-size="{size}"'
            f' font-weight="{weight}" fill="{fill}" text-anchor="{svg_anchor}">{html.escape(content)}</text>'
        )
        self._ops.append((layer, "text", (x, y, content, size, fill, style, anchor), {}))

    # --- 标准 UML 箭头图元（加粗高对比度，缩放至文档页宽依然清晰可辨） ---
    def arrow_open(self, x_from: float, y_from: float, x_tip: float, y_tip: float, color: str = "#1E293B", size: float = 10.5) -> None:
        ang = math.atan2(y_tip - y_from, x_tip - x_from)
        spread = 0.48
        x1 = x_tip - size * math.cos(ang - spread)
        y1 = y_tip - size * math.sin(ang - spread)
        x2 = x_tip - size * math.cos(ang + spread)
        y2 = y_tip - size * math.sin(ang + spread)
        self.line(x1, y1, x_tip, y_tip, stroke=color, stroke_width=1.9, layer="over")
        self.line(x2, y2, x_tip, y_tip, stroke=color, stroke_width=1.9, layer="over")

    def arrow_filled(self, x_from: float, y_from: float, x_tip: float, y_tip: float, color: str = "#0F172A", size: float = 11.0) -> None:
        ang = math.atan2(y_tip - y_from, x_tip - x_from)
        spread = 0.44
        p1 = (x_tip, y_tip)
        p2 = (x_tip - size * math.cos(ang - spread), y_tip - size * math.sin(ang - spread))
        p3 = (x_tip - size * math.cos(ang + spread), y_tip - size * math.sin(ang + spread))
        self.polygon([p1, p2, p3], fill=color, stroke=color, stroke_width=1.4, layer="over")

    def arrow_hollow_triangle(self, x_from: float, y_from: float, x_tip: float, y_tip: float, color: str = "#1E293B", size: float = 14.0) -> Tuple[float, float]:
        """在接口边界绘制空心三角，并返回线段应在三角底边停止的坐标点，避免虚线穿入空心三角内部。"""
        ang = math.atan2(y_tip - y_from, x_tip - x_from)
        spread = 0.48
        p1 = (x_tip, y_tip)
        p2 = (x_tip - size * math.cos(ang - spread), y_tip - size * math.sin(ang - spread))
        p3 = (x_tip - size * math.cos(ang + spread), y_tip - size * math.sin(ang + spread))
        self.polygon([p1, p2, p3], fill="#FFFFFF", stroke=color, stroke_width=1.9, layer="over")
        base_mid = ((p2[0] + p3[0]) / 2.0, (p2[1] + p3[1]) / 2.0)
        return base_mid

    def to_svg(self) -> str:
        parts = [
            f'<?xml version="1.0" encoding="UTF-8"?>',
            f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {self.width} {self.height}" width="{self.width}" height="{self.height}">',
            f'<rect x="0" y="0" width="{self.width}" height="{self.height}" fill="{self.bg}"/>',
        ]
        parts.extend(self.svg_Under)
        parts.extend(self.svg_Main)
        parts.extend(self.svg_Over)
        parts.append("</svg>\n")
        return "\n".join(parts)

    def save(self, svg_path: Path, png_path: Path) -> None:
        svg_path.parent.mkdir(parents=True, exist_ok=True)
        svg_path.write_text(self.to_svg(), encoding="utf-8")
        if Image is None:
            raise RuntimeError("Pillow (PIL) is required to render PNG diagrams")
        s = self.SCALE
        img = Image.new("RGBA", (self.width * s, self.height * s), self._rgba(self.bg, 1.0))
        draw = ImageDraw.Draw(img, "RGBA")
        for layer_name in ("under", "main", "over"):
            for op_layer, kind, args, _ in self._ops:
                if op_layer != layer_name:
                    continue
                self._draw_pil_op(draw, kind, args, s)
        final_img = img.resize((self.width, self.height), Image.Resampling.LANCZOS).convert("RGB")
        final_img.save(png_path, format="PNG", optimize=True)

    @staticmethod
    def _rgba(hex_color: str, opacity: float = 1.0) -> Tuple[int, int, int, int]:
        hc = hex_color.lstrip("#")
        r, g, b = int(hc[0:2], 16), int(hc[2:4], 16), int(hc[4:6], 16)
        return (r, g, b, int(round(opacity * 255)))

    def _draw_dashed_pil(self, draw, x1: float, y1: float, x2: float, y2: float, color, width: int, s: int) -> None:
        dist = math.hypot(x2 - x1, y2 - y1)
        if dist < 1e-3:
            return
        dash, gap = 6.0 * s, 4.0 * s
        ux, uy = (x2 - x1) / dist, (y2 - y1) / dist
        pos = 0.0
        while pos < dist:
            end = min(pos + dash, dist)
            draw.line([(x1 + ux * pos, y1 + uy * pos), (x1 + ux * end, y1 + uy * end)], fill=color, width=width)
            pos += dash + gap

    def _draw_pil_op(self, draw, kind: str, args: tuple, s: int) -> None:
        if kind == "rect":
            x, y, w, h, fill, stroke, sw, rx, dashed, opacity = args
            x0, y0, x1, y1 = x * s, y * s, (x + w) * s, (y + h) * s
            fill_rgba = None if fill == "none" else self._rgba(fill, opacity)
            stroke_rgba = None if stroke == "none" or sw <= 0 else self._rgba(stroke, 1.0)
            pw = max(1, int(round(sw * s)))
            if rx > 0 and not dashed:
                draw.rounded_rectangle([x0, y0, x1, y1], radius=rx * s, fill=fill_rgba, outline=stroke_rgba, width=pw)
            else:
                if fill_rgba is not None:
                    draw.rectangle([x0, y0, x1, y1], fill=fill_rgba, outline=None)
                if stroke_rgba is not None:
                    if dashed:
                        self._draw_dashed_pil(draw, x0, y0, x1, y0, stroke_rgba, pw, s)
                        self._draw_dashed_pil(draw, x1, y0, x1, y1, stroke_rgba, pw, s)
                        self._draw_dashed_pil(draw, x1, y1, x0, y1, stroke_rgba, pw, s)
                        self._draw_dashed_pil(draw, x0, y1, x0, y0, stroke_rgba, pw, s)
                    else:
                        draw.rectangle([x0, y0, x1, y1], fill=None, outline=stroke_rgba, width=pw)
        elif kind == "line":
            x1, y1, x2, y2, stroke, sw, dashed = args
            c = self._rgba(stroke, 1.0)
            pw = max(1, int(round(sw * s)))
            if dashed:
                self._draw_dashed_pil(draw, x1 * s, y1 * s, x2 * s, y2 * s, c, pw, s)
            else:
                draw.line([(x1 * s, y1 * s), (x2 * s, y2 * s)], fill=c, width=pw)
        elif kind == "polygon":
            pts, fill, stroke, sw = args
            s_pts = [(p[0] * s, p[1] * s) for p in pts]
            fc = None if fill == "none" else self._rgba(fill, 1.0)
            sc = None if stroke == "none" else self._rgba(stroke, 1.0)
            draw.polygon(s_pts, fill=fc, outline=sc, width=max(1, int(round(sw * s))))
        elif kind == "circle":
            cx, cy, r, fill, stroke, sw = args
            fc = None if fill == "none" else self._rgba(fill, 1.0)
            sc = None if stroke == "none" else self._rgba(stroke, 1.0)
            draw.ellipse([(cx - r) * s, (cy - r) * s, (cx + r) * s, (cy + r) * s], fill=fc, outline=sc, width=max(1, int(round(sw * s))))
        elif kind == "text":
            x, y, content, size, fill, style, anchor = args
            has_cjk = any(ord(ch) > 127 for ch in content)
            font_style = "regular" if (style == "mono" and has_cjk) else style
            font = get_pil_font(font_style, size * s)
            c = self._rgba(fill, 1.0)
            tw = 0.0
            if font is not None:
                bbox = font.getbbox(content)
                tw = float(bbox[2] - bbox[0])
            px = x * s - (tw / 2.0 if anchor == "middle" else (tw if anchor == "end" else 0.0))
            py = y * s
            draw.text((px, py), content, font=font, fill=c)


# ---------------------------------------------------------------------------
# 3. 几何碰撞与穿框自检引擎
# ---------------------------------------------------------------------------

@dataclass
class BoxRect:
    id: str
    x: float
    y: float
    w: float
    h: float

    @property
    def x2(self) -> float:
        return self.x + self.w

    @property
    def y2(self) -> float:
        return self.y + self.h

    @property
    def cx(self) -> float:
        return self.x + self.w / 2.0

    @property
    def cy(self) -> float:
        return self.y + self.h / 2.0

    def port(self, side: str, ratio: float = 0.5) -> Tuple[float, float]:
        if side == "top":
            return (self.x + self.w * ratio, self.y)
        if side == "bottom":
            return (self.x + self.w * ratio, self.y2)
        if side == "left":
            return (self.x, self.y + self.h * ratio)
        if side == "right":
            return (self.x2, self.y + self.h * ratio)
        raise ValueError(f"Unknown side: {side}")


def rects_overlap(a: BoxRect, b: BoxRect, min_gap: float = 14.0) -> bool:
    return not (
        a.x2 + min_gap <= b.x
        or b.x2 + min_gap <= a.x
        or a.y2 + min_gap <= b.y
        or b.y2 + min_gap <= a.y
    )


def segment_intersects_rect(p1: Tuple[float, float], p2: Tuple[float, float], r: BoxRect, pad: float = 4.0) -> bool:
    """Liang-Barsky 线段与外扩矩形碰撞检测（严禁连线穿过任何非端点类框）。"""
    rx0, ry0, rx1, ry1 = r.x - pad, r.y - pad, r.x2 + pad, r.y2 + pad
    dx, dy = p2[0] - p1[0], p2[1] - p1[1]
    t0, t1 = 0.0, 1.0
    for p, q in ((-dx, p1[0] - rx0), (dx, rx1 - p1[0]), (-dy, p1[1] - ry0), (dy, ry1 - p1[1])):
        if abs(p) < 1e-9:
            if q < 0:
                return False
        else:
            t = q / p
            if p < 0:
                if t > t1:
                    return False
                if t > t0:
                    t0 = t
            else:
                if t < t0:
                    return False
                if t < t1:
                    t1 = t
    return t0 <= t1


# ---------------------------------------------------------------------------
# 4. 严格 UML 类图构建器
# ---------------------------------------------------------------------------

@dataclass
class UmlClassSpec:
    id: str
    x: float
    y: float
    w: float
    name: str
    stereotype: Optional[str] = None
    attrs: Sequence[str] = ()
    methods: Sequence[str] = ()
    header_fill: str = "#F1F5F9"
    border: str = "#334155"
    dashed: bool = False
    is_center_focus: bool = False


class ClassDiagramBuilder:
    def __init__(self, title: str, subtitle: str, width: int, height: int) -> None:
        self.title = title
        self.subtitle = subtitle
        self.canvas = DualCanvas(width, height, bg="#FFFFFF")
        self.specs: Dict[str, UmlClassSpec] = {}
        self.boxes: Dict[str, BoxRect] = {}
        self.canvas.rect(0, 0, width, 68, fill="#F8FAFC", stroke="none", stroke_width=0, layer="under")
        self.canvas.line(0, 68, width, 68, stroke="#CBD5E1", stroke_width=1.5, layer="under")
        self.canvas.text(28, 14, title, size=19, style="bold", fill="#0F172A")
        self.canvas.text(28, 41, subtitle, size=12, style="regular", fill="#334155")
        self._draw_uml_class_legend(width)

    def _draw_uml_class_legend(self, width: int) -> None:
        lx, ly, lw, lh = width - 434, 9, 410, 50
        self.canvas.rect(lx, ly, lw, lh, fill="#FFFFFF", stroke="#94A3B8", stroke_width=1.4, rx=6, layer="main")
        self.canvas.text(lx + 10, ly + 7, "UML图例", size=11, style="bold", fill="#0F172A")
        # 实现 (虚线 + 空心三角)
        stop = self.canvas.arrow_hollow_triangle(lx + 74, ly + 14, lx + 114, ly + 14, color="#1E293B", size=10.5)
        self.canvas.line(lx + 74, ly + 14, stop[0], stop[1], stroke="#1E293B", stroke_width=1.7, dashed=True)
        self.canvas.text(lx + 120, ly + 7, "实现接口", size=11, style="bold", fill="#1E293B")
        # 关联 (实线 + 开放箭头)
        self.canvas.line(lx + 188, ly + 14, lx + 228, ly + 14, stroke="#1E293B", stroke_width=1.8)
        self.canvas.arrow_open(lx + 188, ly + 14, lx + 228, ly + 14, color="#1E293B", size=8.5)
        self.canvas.text(lx + 234, ly + 7, "关联 (角色名/多重性)", size=11, style="bold", fill="#1E293B")
        # 依赖 (虚线 + 开放箭头)
        self.canvas.line(lx + 74, ly + 36, lx + 114, ly + 36, stroke="#334155", stroke_width=1.7, dashed=True)
        self.canvas.arrow_open(lx + 74, ly + 36, lx + 114, ly + 36, color="#334155", size=8.5)
        self.canvas.text(lx + 120, ly + 29, "依赖调用", size=11, style="bold", fill="#334155")
        # 中心焦点类框
        self.canvas.rect(lx + 190, ly + 29, 28, 14, fill="#EFF6FF", stroke="#1D4ED8", stroke_width=2.5)
        self.canvas.text(lx + 226, ly + 29, "核心焦点类 (加粗边框)", size=11, style="bold", fill="#1E3A8A")

    def add_class(self, spec: UmlClassSpec) -> BoxRect:
        # 1. 严查多属性挤压在同一行（禁止 "- a, b"）并自适应放大可读字号（12px 优先，超长行回退 11px）
        for a in spec.attrs:
            if "," in a.split(":")[0]:
                raise AssertionError(f"[{self.title}] 类 {spec.name} 属性区禁止同行罗列多个字段: {a}")
            if estimate_text_width(a, 11, "mono") > spec.w - 18:
                raise AssertionError(f"[{self.title}] 类 {spec.name} 属性文本超出框宽 ({spec.w}px): {a}")
        for m in spec.methods:
            if estimate_text_width(m, 11, "mono") > spec.w - 18:
                raise AssertionError(f"[{self.title}] 类 {spec.name} 方法签名超出框宽 ({spec.w}px): {m}")
        if estimate_text_width(spec.name, 13, "bold") > spec.w - 16:
            raise AssertionError(f"[{self.title}] 类名超出框宽 ({spec.w}px): {spec.name}")

        all_members = list(spec.attrs) + list(spec.methods)
        member_sz = 12 if all(estimate_text_width(t, 12, "mono") <= spec.w - 20 for t in all_members) else 11
        name_sz = 15 if estimate_text_width(spec.name, 15, "bold") <= spec.w - 20 else (
            14 if estimate_text_width(spec.name, 14, "bold") <= spec.w - 18 else 13
        )

        header_h = 46.0 if spec.stereotype else 30.0
        attr_h = max(20.0, len(spec.attrs) * 17.0 + 10.0)
        meth_h = max(22.0, len(spec.methods) * 17.0 + 10.0)
        total_h = header_h + attr_h + meth_h

        box = BoxRect(spec.id, spec.x, spec.y, spec.w, total_h)
        self.specs[spec.id] = spec
        self.boxes[spec.id] = box

        sw = 2.8 if spec.is_center_focus else 1.8
        if not spec.dashed:
            self.canvas.rect(box.x + 3, box.y + 3, box.w, box.h, fill="#E2E8F0", stroke="none", stroke_width=0, layer="under")
        self.canvas.rect(box.x, box.y, box.w, box.h, fill="#FFFFFF", stroke=spec.border, stroke_width=sw, dashed=spec.dashed)
        self.canvas.rect(box.x, box.y, box.w, header_h, fill=spec.header_fill, stroke=spec.border, stroke_width=sw, dashed=spec.dashed)

        cy = box.y + 5
        if spec.stereotype:
            self.canvas.text(box.cx, cy, spec.stereotype, size=11, style="bold", fill="#334155", anchor="middle")
            cy += 17
        else:
            cy += 2
        self.canvas.text(box.cx, cy, spec.name, size=name_sz, style="bold", fill="#0F172A", anchor="middle")

        # 分隔线 1 (属性区)
        y_attr = box.y + header_h
        self.canvas.line(box.x, y_attr, box.x2, y_attr, stroke=spec.border, stroke_width=1.35)
        ay = y_attr + 4
        for a in spec.attrs:
            self.canvas.text(box.x + 10, ay, a, size=member_sz, style="mono", fill="#0F172A")
            ay += 17

        # 分隔线 2 (操作区)
        y_meth = y_attr + attr_h
        self.canvas.line(box.x, y_meth, box.x2, y_meth, stroke=spec.border, stroke_width=1.35)
        my = y_meth + 4
        for m in spec.methods:
            self.canvas.text(box.x + 10, my, m, size=member_sz, style="mono", fill="#0F172A")
            my += 17

        return box

    def assert_no_overlap(self, min_gap: float = 16.0) -> None:
        items = list(self.boxes.values())
        for i in range(len(items)):
            for j in range(i + 1, len(items)):
                if rects_overlap(items[i], items[j], min_gap=min_gap):
                    raise AssertionError(
                        f"[{self.title}] 类框发生重叠或间距不足 {min_gap}px: {items[i].id} vs {items[j].id}"
                    )

    def add_relation(
        self,
        src_id: str,
        dst_id: str,
        kind: str,
        src_port: Tuple[str, float],
        dst_port: Tuple[str, float],
        waypoints: Sequence[Tuple[float, float]] = (),
        role_name: Optional[str] = None,
        multiplicity: Optional[str] = None,
        color: str = "#334155",
    ) -> None:
        if kind == "dependency" and (role_name or multiplicity):
            raise AssertionError(f"[{self.title}] dependency 线上严禁标注文字: {src_id} -> {dst_id}")
        if kind == "association" and not role_name:
            raise AssertionError(f"[{self.title}] association 必须标注简短名词 role name: {src_id} -> {dst_id}")

        b_src = self.boxes[src_id]
        b_dst = self.boxes[dst_id]
        p_start = b_src.port(src_port[0], src_port[1])
        p_end = b_dst.port(dst_port[0], dst_port[1])
        pts: List[Tuple[float, float]] = [p_start, *waypoints, p_end]

        # 严查连线穿过任何非端点类框
        for bid, box in self.boxes.items():
            if bid in (src_id, dst_id):
                continue
            for k in range(len(pts) - 1):
                if segment_intersects_rect(pts[k], pts[k + 1], box, pad=5.0):
                    raise AssertionError(
                        f"[{self.title}] 连线 {src_id} -> {dst_id} 穿过了非端点类框 {bid} (段 {pts[k]} -> {pts[k+1]})"
                    )

        prev = pts[-2]
        if kind == "realization":
            if self.specs[dst_id].stereotype != "«interface»":
                raise AssertionError(f"[{self.title}] realization 终点必须是 «interface»: {dst_id}")
            stop_pt = self.canvas.arrow_hollow_triangle(prev[0], prev[1], p_end[0], p_end[1], color=color)
            draw_pts = [*pts[:-1], stop_pt]
            self.canvas.polyline(draw_pts, stroke=color, stroke_width=1.85, dashed=True)
        elif kind == "dependency":
            self.canvas.polyline(pts, stroke=color, stroke_width=1.75, dashed=True)
            self.canvas.arrow_open(prev[0], prev[1], p_end[0], p_end[1], color=color, size=10.5)
        elif kind == "association":
            self.canvas.polyline(pts, stroke=color, stroke_width=1.9, dashed=False)
            self.canvas.arrow_open(prev[0], prev[1], p_end[0], p_end[1], color=color, size=10.0)
            self._place_association_labels(prev, p_end, dst_port[0], role_name, multiplicity, color)
        else:
            raise ValueError(f"Unknown relation kind: {kind}")

    def _place_association_labels(
        self,
        prev: Tuple[float, float],
        end: Tuple[float, float],
        dst_side: str,
        role_name: str,
        multiplicity: Optional[str],
        color: str,
    ) -> None:
        """将 role name 紧靠关联目标端放置，并与 multiplicity 严格分置在连线两侧。"""
        dx, dy = end[0] - prev[0], end[1] - prev[1]
        is_horiz = abs(dx) >= abs(dy)
        if is_horiz:
            if dst_side == "left":
                rx = end[0] - 9
                anchor = "end"
            else:
                rx = end[0] + 9
                anchor = "start"
            # 水平线：role_name 在线上方，multiplicity 在线下方
            self.canvas.text(rx, end[1] - 19, role_name, size=12, style="bold", fill="#0F172A", anchor=anchor, bg_halo="#FFFFFF")
            if multiplicity:
                self.canvas.text(rx, end[1] + 5, multiplicity, size=11, style="bold", fill="#334155", anchor=anchor, bg_halo="#FFFFFF")
        else:
            ry = end[1] - 21 if dst_side == "top" else end[1] + 7
            # 垂直线：role_name 在线右侧，multiplicity 在线左侧
            self.canvas.text(end[0] + 9, ry, role_name, size=12, style="bold", fill="#0F172A", anchor="start", bg_halo="#FFFFFF")
            if multiplicity:
                self.canvas.text(end[0] - 9, ry, multiplicity, size=11, style="bold", fill="#334155", anchor="end", bg_halo="#FFFFFF")

    def finish(self, name: str) -> None:
        self.assert_no_overlap(min_gap=14.0)
        self.canvas.save(OUTPUT_DIR / f"{name}.svg", OUTPUT_DIR / f"{name}.png")


# ---------------------------------------------------------------------------
# 5. 严格 UML 顺序图构建器
# ---------------------------------------------------------------------------

@dataclass
class LifelineSpec:
    id: str
    cx: float
    w: float
    label: str
    is_metaclass: bool = False


@dataclass
class ExecBar:
    ll_id: str
    top: float
    bottom: float
    level: int = 0
    is_outer_caller: bool = False

    def x_bounds(self, cx: float) -> Tuple[float, float]:
        offset = self.level * 7.0
        return (cx - 7.0 + offset, cx + 7.0 + offset)


@dataclass
class FragmentBox:
    kind: str
    guard: str
    x1: float
    x2: float
    y1: float
    y2: float
    divider_y: Optional[float] = None
    else_guard: Optional[str] = None


class SequenceDiagramBuilder:
    HEADER_Y = 76.0
    HEADER_H = 44.0
    BAR_W = 14.0

    def __init__(self, title: str, subtitle: str, width: int, height: int, max_y: Optional[float] = None) -> None:
        self.title = title
        self.subtitle = subtitle
        self.width = width
        self.height = height
        self.lifeline_end_y = max_y if max_y else height - 28.0
        self.canvas = DualCanvas(width, height, bg="#FFFFFF")
        self.lifelines: List[LifelineSpec] = []
        self.ll_map: Dict[str, LifelineSpec] = {}
        self.bars: List[ExecBar] = []
        self.fragments: List[FragmentBox] = []
        self.sync_counter = 0

        self.canvas.rect(0, 0, width, 66, fill="#F8FAFC", stroke="none", stroke_width=0, layer="under")
        self.canvas.line(0, 66, width, 66, stroke="#CBD5E1", stroke_width=1.5, layer="under")
        self.canvas.text(28, 13, title, size=19, style="bold", fill="#0F172A")
        self.canvas.text(28, 40, subtitle, size=12, style="regular", fill="#334155")
        self._draw_uml_seq_legend(width)

    def _draw_uml_seq_legend(self, width: int) -> None:
        lx, ly, lw, lh = width - 442, 8, 418, 50
        self.canvas.rect(lx, ly, lw, lh, fill="#FFFFFF", stroke="#94A3B8", stroke_width=1.4, rx=6, layer="main")
        self.canvas.text(lx + 10, ly + 7, "UML图例", size=11, style="bold", fill="#0F172A")
        # 同步消息
        self.canvas.line(lx + 74, ly + 14, lx + 114, ly + 14, stroke="#0F172A", stroke_width=1.9)
        self.canvas.arrow_filled(lx + 74, ly + 14, lx + 114, ly + 14, color="#0F172A", size=9.5)
        self.canvas.text(lx + 120, ly + 7, "编号同步调用", size=11, style="bold", fill="#0F172A")
        # 返回 / 异常
        self.canvas.line(lx + 214, ly + 14, lx + 254, ly + 14, stroke="#B91C1C", stroke_width=1.7, dashed=True)
        self.canvas.arrow_open(lx + 214, ly + 14, lx + 254, ly + 14, color="#B91C1C", size=8.5)
        self.canvas.text(lx + 260, ly + 7, "返回 / 异常传播", size=11, style="bold", fill="#991B1B")
        # 激活执行条 & 片段
        self.canvas.rect(lx + 76, ly + 29, 14, 14, fill="#DBEAFE", stroke="#1E3A8A", stroke_width=1.6)
        self.canvas.text(lx + 98, ly + 29, "独立激活执行条", size=11, style="bold", fill="#1E3A8A")
        self.canvas.rect(lx + 214, ly + 29, 34, 14, fill="#E2E8F0", stroke="#334155", stroke_width=1.4)
        self.canvas.text(lx + 220, ly + 29, "alt", size=10, style="bold", fill="#0F172A")
        self.canvas.text(lx + 256, ly + 29, "条件/可选控制片段", size=11, style="bold", fill="#334155")

    def add_lifeline(self, ll_id: str, cx: float, w: float, label: str, is_metaclass: bool = False) -> None:
        if not self.lifelines:
            if ": 调用者" not in label:
                raise AssertionError(f"[{self.title}] 最左侧 lifeline 必须为 'obj: 调用者'，当前为: {label}")
        else:
            prev = self.lifelines[-1]
            if (prev.cx + prev.w / 2.0 + 10.0) > (cx - w / 2.0):
                raise AssertionError(f"[{self.title}] 相邻 lifeline box 重叠或间距过小: {prev.id} vs {ll_id}")

        spec = LifelineSpec(ll_id, cx, w, label, is_metaclass)
        self.lifelines.append(spec)
        self.ll_map[ll_id] = spec

        bx = cx - w / 2.0
        self.canvas.rect(bx + 2, self.HEADER_Y + 2, w, self.HEADER_H, fill="#E2E8F0", stroke="none", stroke_width=0, rx=4, layer="under")
        self.canvas.rect(bx, self.HEADER_Y, w, self.HEADER_H, fill="#EFF6FF", stroke="#1E3A8A", stroke_width=1.8, rx=4)
        if is_metaclass:
            self.canvas.text(cx, self.HEADER_Y + 5, "«MetaClass»", size=11, style="bold", fill="#334155", anchor="middle")
            fsize = self._fit_font_size(label, w - 12, start_size=13)
            self.canvas.text(cx, self.HEADER_Y + 22, label, size=fsize, style="bold", fill="#0F172A", anchor="middle")
        else:
            fsize = self._fit_font_size(label, w - 12, start_size=13)
            self.canvas.text(cx, self.HEADER_Y + 13, label, size=fsize, style="bold", fill="#0F172A", anchor="middle")

        self.canvas.line(cx, self.HEADER_Y + self.HEADER_H, cx, self.lifeline_end_y, stroke="#475569", stroke_width=1.5, dashed=True, layer="under")

    @staticmethod
    def _fit_font_size(text: str, max_w: float, start_size: int = 12) -> int:
        for sz in range(start_size, 8, -1):
            if estimate_text_width(text, sz, "bold") <= max_w:
                return sz
        raise AssertionError(f"Lifeline 文本过长溢出 ({text}, max_w={max_w})")

    def start_outer_caller_bar(self, ll_id: str, top: float, bottom: float) -> ExecBar:
        bar = ExecBar(ll_id, top, bottom, level=0, is_outer_caller=True)
        self.bars.append(bar)
        self._draw_bar(bar, fill="#E2E8F0")
        return bar

    def _draw_bar(self, bar: ExecBar, fill: str = "#DBEAFE") -> None:
        cx = self.ll_map[bar.ll_id].cx
        x0, x1 = bar.x_bounds(cx)
        self.canvas.rect(x0, bar.top, x1 - x0, bar.bottom - bar.top, fill=fill, stroke="#1E3A8A", stroke_width=1.65, layer="main")

    def _find_active_bar(self, ll_id: str, y: float) -> ExecBar:
        candidates = [b for b in self.bars if b.ll_id == ll_id and b.top - 0.5 <= y <= b.bottom + 0.5]
        if not candidates:
            raise AssertionError(f"[{self.title}] 在 y={y} 处 lifeline '{ll_id}' 无激活的 execution specification!")
        return max(candidates, key=lambda b: b.level)

    def sync_call(
        self,
        from_id: str,
        to_id: str,
        y: float,
        duration: float,
        signature: str,
        bar_fill: str = "#DBEAFE",
    ) -> ExecBar:
        """
        绘制编号同步调用消息，并自动为被调用方创建独立短 execution specification：
        - 箭头精确落在被调方执行条顶边靠近消息来向的端点；
        - 校验同一被调方连续两次独立调用的执行条不得合并或重叠。
        """
        self.sync_counter += 1
        numbered = f"{self.sync_counter}: {signature}"
        sender_bar = self._find_active_bar(from_id, y)
        s_cx = self.ll_map[from_id].cx
        t_cx = self.ll_map[to_id].cx
        sx0, sx1 = sender_bar.x_bounds(s_cx)

        if from_id == to_id:
            callee_bar = ExecBar(to_id, y + 14.0, y + 14.0 + duration, level=sender_bar.level + 1)
            self.bars.append(callee_bar)
            self._draw_bar(callee_bar, fill="#EFF6FF")
            cx0, cx1 = callee_bar.x_bounds(t_cx)
            loop_x = sx1 + 36.0
            self.canvas.polyline([(sx1, y), (loop_x, y), (loop_x, callee_bar.top), (cx1, callee_bar.top)], stroke="#0F172A", stroke_width=1.8, layer="over")
            self.canvas.arrow_filled(loop_x, callee_bar.top, cx1, callee_bar.top, color="#0F172A", size=9.5)
            msg_sz = 12 if sx1 + 8 + estimate_text_width(numbered, 12, "bold") <= self.width - 10 else 11
            if sx1 + 8 + estimate_text_width(numbered, msg_sz, "bold") <= self.width - 10:
                self.canvas.text(sx1 + 8, y - 17, numbered, size=msg_sz, style="bold", fill="#0F172A", anchor="start", bg_halo="#FFFFFF")
            else:
                self.canvas.text(sx0 - 8, y - 17, numbered, size=11, style="bold", fill="#0F172A", anchor="end", bg_halo="#FFFFFF")
            return callee_bar

        # 检查被调用方不存在与 [y, y+duration] 重叠或紧贴合并的同层执行条
        for b in self.bars:
            if b.ll_id == to_id and b.level == 0 and not b.is_outer_caller:
                if not (b.bottom + 6.0 <= y or (y + duration) + 6.0 <= b.top):
                    raise AssertionError(
                        f"[{self.title}] 被调方 {to_id} 的连续调用执行条发生重叠或间距不足 6px: [{b.top},{b.bottom}] vs [{y},{y+duration}]"
                    )

        callee_bar = ExecBar(to_id, y, y + duration, level=0)
        self.bars.append(callee_bar)
        self._draw_bar(callee_bar, fill=bar_fill)
        tx0, tx1 = callee_bar.x_bounds(t_cx)

        if s_cx < t_cx:
            x_start, x_tip = sx1, tx0  # 从左向右：精确落顶边左端点！
            lx = x_start + 8
            anchor = "start"
            msg_sz = 12 if lx + estimate_text_width(numbered, 12, "bold") <= self.width - 10 else 11
        else:
            x_start, x_tip = sx0, tx1  # 从右向左：精确落顶边右端点！
            lx = x_start - 8
            anchor = "end"
            msg_sz = 12 if lx - estimate_text_width(numbered, 12, "bold") >= 10 else 11

        self.canvas.line(x_start, y, x_tip, y, stroke="#0F172A", stroke_width=1.85, layer="over")
        self.canvas.arrow_filled(x_start, y, x_tip, y, color="#0F172A", size=10.5)
        self.canvas.text(lx, y - 18, numbered, size=msg_sz, style="bold", fill="#0F172A", anchor=anchor, bg_halo="#FFFFFF")
        return callee_bar

    def reply(self, from_id: str, to_id: str, y: float, label: str, is_exception: bool = False) -> None:
        """从发送方激活执行条边缘发出不编号虚线空心箭头，落到接收方激活执行条边缘。"""
        s_bar = self._find_active_bar(from_id, y)
        r_bar = self._find_active_bar(to_id, y)
        s_cx = self.ll_map[from_id].cx
        r_cx = self.ll_map[to_id].cx
        sx0, sx1 = s_bar.x_bounds(s_cx)
        rx0, rx1 = r_bar.x_bounds(r_cx)

        color = "#B91C1C" if is_exception else "#1E293B"
        if s_cx > r_cx:
            x_start, x_tip = sx0, rx1
            lx = (x_start + x_tip) / 2.0
        else:
            x_start, x_tip = sx1, rx0
            lx = (x_start + x_tip) / 2.0

        self.canvas.line(x_start, y, x_tip, y, stroke=color, stroke_width=1.75, dashed=True, layer="over")
        self.canvas.arrow_open(x_start, y, x_tip, y, color=color, size=9.5)
        self.canvas.text(lx, y - 18, label, size=12, style="bold", fill=color, anchor="middle", bg_halo="#FFFFFF")

    def add_fragment(
        self,
        kind: str,
        guard: str,
        left_ll: str,
        right_ll: str,
        y1: float,
        y2: float,
        divider_y: Optional[float] = None,
        else_guard: Optional[str] = None,
    ) -> None:
        l_spec = self.ll_map[left_ll]
        r_spec = self.ll_map[right_ll]
        x1 = l_spec.cx - l_spec.w / 2.0 - 10.0
        x2 = r_spec.cx + r_spec.w / 2.0 + 10.0
        frag = FragmentBox(kind, guard, x1, x2, y1, y2, divider_y, else_guard)
        self.fragments.append(frag)

        # 绘制在底层（under），极浅半透明填充绝不遮挡文字与执行条
        self.canvas.rect(x1, y1, x2 - x1, y2 - y1, fill="#F8FAFC", stroke="#334155", stroke_width=1.65, opacity=0.45, layer="under")
        tag_w = max(48.0, estimate_text_width(kind, 12, "bold") + 20.0)
        self.canvas.polygon(
            [(x1, y1), (x1 + tag_w, y1), (x1 + tag_w, y1 + 15), (x1 + tag_w - 8, y1 + 24), (x1, y1 + 24)],
            fill="#DBEAFE",
            stroke="#1E3A8A",
            stroke_width=1.5,
            layer="under",
        )
        guard_x = max(x1 + tag_w + 10.0, l_spec.cx + 14.0)
        self.canvas.text(x1 + 8, y1 + 4, kind, size=12, style="bold", fill="#0F172A", layer="over")
        self.canvas.text(guard_x, y1 + 4, f"[{guard}]", size=12, style="bold", fill="#1E293B", bg_halo="#FFFFFF", layer="over")

        if divider_y is not None:
            self.canvas.line(x1, divider_y, x2, divider_y, stroke="#334155", stroke_width=1.5, dashed=True, layer="under")
            if else_guard:
                self.canvas.text(l_spec.cx + 14.0, divider_y + 6, f"[{else_guard}]", size=12, style="bold", fill="#991B1B", bg_halo="#FFFFFF", layer="over")

    def assert_geometry(self) -> None:
        for frag in self.fragments:
            border_ys = [frag.y1, frag.y2] + ([frag.divider_y] if frag.divider_y is not None else [])
            for b in self.bars:
                if b.is_outer_caller:
                    continue
                cx = self.ll_map[b.ll_id].cx
                if not (frag.x1 <= cx <= frag.x2):
                    continue
                # 表示整个外层公共方法调用的 enclosing caller 长执行条（完整包住整个片段上下界且留有 >=10px 余量）允许跨越片段框
                if b.top <= frag.y1 - 10.0 and b.bottom >= frag.y2 + 10.0:
                    continue
                for by in border_ys:
                    # 片段内部被调方执行条严禁跨过片段上/下/分隔边界，且顶底边须与框线保留 >= 6px 间距
                    if (b.top < by < b.bottom) or abs(b.top - by) < 6.0 or abs(b.bottom - by) < 6.0:
                        raise AssertionError(
                            f"[{self.title}] 执行条 ({b.ll_id}: [{b.top},{b.bottom}]) 与 {frag.kind} 边框 y={by} 相交或间距不足!"
                        )

    def finish(self, name: str) -> None:
        self.assert_geometry()
        self.canvas.save(OUTPUT_DIR / f"{name}.svg", OUTPUT_DIR / f"{name}.png")


# ---------------------------------------------------------------------------
# 6. 14 张 RBAC3 设计图完整定义
# ---------------------------------------------------------------------------

def build_package_architecture() -> None:
    c = DualCanvas(1480, 900, bg="#FFFFFF")
    c.rect(0, 0, 1480, 68, fill="#F8FAFC", stroke="none", stroke_width=0, layer="under")
    c.line(0, 68, 1480, 68, stroke="#CBD5E1", stroke_width=1.5, layer="under")
    c.text(30, 14, "RBAC3 单工程六边形架构、四设计范式与双运行平面总览图", size=20, style="bold")
    c.text(30, 42, "锚定工程 com.xmu.rbac3 真实包结构 · Spring Security 粗粒度守门 + Service/Domain 细粒度鉴权 + 课程中心同源网关集成", size=12, fill="#334155")

    # 右上角双平面色彩图例
    c.rect(1090, 11, 362, 46, fill="#FFFFFF", stroke="#94A3B8", stroke_width=1.4, rx=6)
    c.rect(1104, 21, 14, 12, fill="#EFF6FF", stroke="#1D4ED8", stroke_width=1.6)
    c.text(1124, 19, "Servlet MVC+JPA 读写平面 (:8081)", size=11, style="bold", fill="#1E3A8A")
    c.rect(1104, 38, 14, 12, fill="#FEF3C7", stroke="#D97706", stroke_width=1.6)
    c.text(1124, 36, "FullPower WebFlux+R2DBC 高频读平面 (:8082)", size=11, style="bold", fill="#92400E")

    # 顶层客户端
    c.rect(40, 80, 660, 62, fill="#EFF6FF", stroke="#2563EB", stroke_width=1.8, rx=6)
    c.text(370, 90, "rbac-web (Vue 3 + TypeScript 任务化四组管理与双平面工作台)", size=14, style="bold", fill="#1E3A8A", anchor="middle")
    c.text(370, 114, "/login 独立守卫 | /api/v1/* (AdminEnvelope + ETag) | /auth/* (冲突自救 + 9 项高频读分流)", size=12, fill="#1E293B", anchor="middle")

    c.rect(760, 80, 680, 62, fill="#ECFDF5", stroke="#059669", stroke_width=1.8, rx=6)
    c.text(1100, 90, "course-project-management (课程管理系统前端 + 固定版本后端)", size=14, style="bold", fill="#065F46", anchor="middle")
    c.text(1100, 114, "UnifiedIdentityClient (/auth/*) | UnifiedAuditClient (/auth/audit-logs) | 同源业务代理 (/api/*)", size=12, fill="#1E293B", anchor="middle")

    # 协议与安全入口层
    c.rect(40, 170, 1400, 118, fill="#F8FAFC", stroke="#334155", stroke_width=1.8, rx=6)
    c.text(56, 179, "共享接入与安全过滤层 (com.xmu.rbac3.api.* & infrastructure.security / integration)", size=14, style="bold")

    c.rect(60, 208, 430, 64, fill="#FFFFFF", stroke="#475569", stroke_width=1.7, rx=4)
    c.text(275, 217, "Spring Security 粗粒度守门 & 课程同源代理", size=13, style="bold", anchor="middle")
    c.text(275, 242, "ServletJwtApiGateFilter | CourseIntegrationProxyFilter (80 路由)", size=11, style="mono", fill="#0F172A", anchor="middle")

    c.rect(515, 208, 435, 64, fill="#FFFFFF", stroke="#475569", stroke_width=1.7, rx=4)
    c.text(732, 217, "共享 Spring MVC Controllers (零鉴权代码)", size=13, style="bold", anchor="middle")
    c.text(732, 242, "Role / Constraint / Governance / Auth / AuthzSim / Log + CloneFactory", size=11, style="mono", fill="#0F172A", anchor="middle")

    c.rect(975, 208, 445, 64, fill="#FEF3C7", stroke="#D97706", stroke_width=1.8, rx=4)
    c.text(1197, 217, "FullPower 专属 WebFlux 函数式高频读平面 (:8082)", size=13, style="bold", fill="#92400E", anchor="middle")
    c.text(1197, 242, "FullPowerReactiveRouterConfig + FullPowerReactiveQueryHandler", size=11, style="mono", fill="#78350F", anchor="middle")

    # 纯契约与共享纯领域层
    c.rect(40, 316, 680, 92, fill="#F1F5F9", stroke="#334155", stroke_width=1.8, rx=6)
    c.text(380, 327, "100% 纯契约层 (com.xmu.rbac3.service.port.*)", size=14, style="bold", anchor="middle")
    c.text(380, 353, "RoleHierarchyGrant | ConstraintManagement | IdentitySession | 4组GovernanceUseCase", size=11, style="mono", anchor="middle")
    c.text(380, 375, "ExternalDirectory | ReactiveHighFrequencyQuery | AuditLogPort (零 boolean 耦合)", size=11, style="mono", fill="#1E293B", anchor="middle")

    c.rect(760, 316, 680, 92, fill="#EEF2FF", stroke="#4F46E5", stroke_width=1.8, rx=6)
    c.text(1100, 327, "100% 纯 JDK 共享领域策略与多态引擎 (com.xmu.rbac3.service.shared.*)", size=14, style="bold", fill="#312E81", anchor="middle")
    c.text(1100, 353, "ConstraintEvaluatorRegistry + 11 类 ConstraintEvaluator (满足 OCP 开闭原则)", size=11, style="mono", anchor="middle")
    c.text(1100, 375, "RbacDerivationAlgorithms | OperatorPrivilegeCeiling | SessionAuthorizationPolicy", size=11, style="mono", fill="#1E293B", anchor="middle")

    # 多范式实现层
    c.rect(40, 438, 1400, 178, fill="#F8FAFC", stroke="#334155", stroke_width=1.8, rx=6)
    c.text(56, 448, "多范式业务实现层 (app.backend-strategy: structured | ddd | fullpower，ArchUnit 强制物理隔离)", size=14, style="bold")

    c.rect(60, 480, 315, 120, fill="#FFFFFF", stroke="#475569", stroke_width=1.7, rx=5)
    c.text(217, 493, "1. structured (事务脚本)", size=13, style="bold", anchor="middle")
    c.text(217, 519, "StructuredRoleHierarchyGrantService", size=11, style="mono", anchor="middle")
    c.text(217, 539, "StructuredConstraintManagementService", size=11, style="mono", anchor="middle")
    c.text(217, 559, "StructuredIdentitySessionService", size=11, style="mono", anchor="middle")
    c.text(217, 580, "(重 Service 线性编排 JPA + 纯策略)", size=11, style="bold", fill="#334155", anchor="middle")

    c.rect(395, 480, 330, 120, fill="#FFFFFF", stroke="#2563EB", stroke_width=1.8, rx=5)
    c.text(560, 493, "2. ddd (纯净聚合根 + 应用编排)", size=13, style="bold", fill="#1D4ED8", anchor="middle")
    c.text(560, 519, "application: DddRoleHierarchyService...", size=11, style="mono", anchor="middle")
    c.text(560, 539, "domain: RoleHierarchyGraph (纯内存)", size=11, style="mono", anchor="middle")
    c.text(560, 559, "domain: UserAccount / UserSessionAggregate", size=11, style="mono", anchor="middle")
    c.text(560, 580, "(零基础设施耦合 · 零 UseCase DTO 耦合)", size=11, style="bold", fill="#1E3A8A", anchor="middle")

    c.rect(745, 480, 345, 120, fill="#FFFFFF", stroke="#7C3AED", stroke_width=1.8, rx=5)
    c.text(917, 493, "3. fullpower (满血领域模型 MVC)", size=13, style="bold", fill="#6D28D9", anchor="middle")
    c.text(917, 519, "薄 Service (仅 @Transactional + 转发)", size=11, style="mono", anchor="middle")
    c.text(917, 539, "FullPower*CatalogService (集合加载/创建)", size=11, style="mono", anchor="middle")
    c.text(917, 559, "FullPowerRoleHierarchy / Role / Session", size=11, style="mono", anchor="middle")
    c.text(917, 580, "(持 transient 窄端口 + reattachCollaborators)", size=11, style="bold", fill="#5B21B6", anchor="middle")

    c.rect(1110, 480, 310, 120, fill="#FFFBEB", stroke="#D97706", stroke_width=1.8, rx=5)
    c.text(1265, 493, "4. fullpower.reactive (响应式流)", size=13, style="bold", fill="#92400E", anchor="middle")
    c.text(1265, 519, "FullPowerReactiveQueryService", size=11, style="mono", anchor="middle")
    c.text(1265, 539, "FullPowerReactiveReadPort", size=11, style="mono", anchor="middle")
    c.text(1265, 559, "复用 FullPowerUserSession 纯函数", size=11, style="mono", anchor="middle")
    c.text(1265, 580, "(9 项高频读 API · 零阻塞 DataSource)", size=11, style="bold", fill="#78350F", anchor="middle")

    # 基础设施层
    c.rect(40, 646, 1400, 108, fill="#F1F5F9", stroke="#334155", stroke_width=1.8, rx=6)
    c.text(56, 656, "聚焦型基础设施适配器与四层 AOP 边界 (com.xmu.rbac3.infrastructure.* & config.*)", size=14, style="bold")
    c.rect(60, 686, 330, 54, fill="#FFFFFF", stroke="#475569", stroke_width=1.6, rx=4)
    c.text(225, 695, "JPA 单一职责适配器 & 快照加载器", size=12, style="bold", anchor="middle")
    c.text(225, 716, "JpaDdd*Adapter | JpaFullPower*Adapter", size=11, style="mono", anchor="middle")

    c.rect(410, 686, 330, 54, fill="#FFFFFF", stroke="#475569", stroke_width=1.6, rx=4)
    c.text(575, 695, "密码学 & 三表 HMAC & RS256 密钥对", size=12, style="bold", anchor="middle")
    c.text(575, 716, "BCrypt(<=72B) | AES-GCM | HMAC | RS256", size=11, style="mono", anchor="middle")

    c.rect(760, 686, 320, 54, fill="#FFFFFF", stroke="#475569", stroke_width=1.6, rx=4)
    c.text(920, 695, "四层有序 AOP & 幂等审计落库", size=12, style="bold", anchor="middle")
    c.text(920, 716, "Order(1->10->20->25) | AuditPersistence", size=11, style="mono", anchor="middle")

    c.rect(1100, 686, 320, 54, fill="#FFFBEB", stroke="#D97706", stroke_width=1.7, rx=4)
    c.text(1260, 695, "R2DBC + Reactive Redis/Mongo 适配", size=12, style="bold", fill="#92400E", anchor="middle")
    c.text(1260, 716, "R2dbcFullPowerAdapter | ReactivePageAcc", size=11, style="mono", anchor="middle")

    # 三存储底座
    c.rect(40, 786, 440, 88, fill="#EFF6FF", stroke="#1D4ED8", stroke_width=1.8, rx=6)
    c.text(260, 802, "权威关系数据库 (MySQL 8 / H2, 21 张表)", size=14, style="bold", fill="#1E3A8A", anchor="middle")
    c.text(260, 828, "JPA (读写事务) 与 R2DBC (高频非阻塞只读) 共库", size=12, fill="#1E293B", anchor="middle")
    c.text(260, 850, "sys_user / sys_user_role / sys_role_ui_resource 逐行 HMAC", size=11, style="mono", fill="#0F172A", anchor="middle")

    c.rect(520, 786, 440, 88, fill="#FEF2F2", stroke="#DC2626", stroke_width=1.8, rx=6)
    c.text(740, 802, "Redis 7 双层读缓存", size=14, style="bold", fill="#991B1B", anchor="middle")
    c.text(740, 828, "Spring Cache (@Cacheable 目录/用户/系统元数据)", size=12, fill="#1E293B", anchor="middle")
    c.text(740, 850, "ScopedAuthzSnapshot (按角色 closure_version 增量失效)", size=11, style="mono", fill="#0F172A", anchor="middle")

    c.rect(1000, 786, 440, 88, fill="#ECFDF5", stroke="#059669", stroke_width=1.8, rx=6)
    c.text(1220, 802, "MongoDB 日志库 (Spring Data MongoDB, 3 集合)", size=14, style="bold", fill="#065F46", anchor="middle")
    c.text(1220, 828, "rbac_operation_logs (30d TTL) | rbac_security_logs (180d)", size=11, style="mono", fill="#0F172A", anchor="middle")
    c.text(1220, 850, "rbac_audit_log_views (afterCommit 幂等审计投影)", size=11, style="mono", fill="#0F172A", anchor="middle")

    # 层间主干流向箭头
    for x in (370, 1100):
        c.line(x, 142, x, 170, stroke="#1E293B", stroke_width=1.9)
        c.arrow_filled(x, 142, x, 170, color="#1E293B")
    for x in (380, 1197):
        c.line(x, 288, x, 316, stroke="#1E293B", stroke_width=1.9)
        c.arrow_open(x, 288, x, 316, color="#1E293B")
    for x in (217, 560, 917, 1265):
        stop = c.arrow_hollow_triangle(x, 438, x, 408, color="#1E293B", size=12.0)
        c.line(x, 438, stop[0], stop[1], stroke="#1E293B", stroke_width=1.8, dashed=True)
        c.line(x, 616, x, 646, stroke="#1E293B", stroke_width=1.9)
        c.arrow_open(x, 616, x, 646, color="#1E293B")
    for x in (260, 740, 1220):
        c.line(x, 754, x, 786, stroke="#1E293B", stroke_width=1.9)
        c.arrow_filled(x, 754, x, 786, color="#1E293B")

    c.save(OUTPUT_DIR / "package-architecture-rbac3.svg", OUTPUT_DIR / "package-architecture-rbac3.png")


def build_package_paradigms_diagram() -> None:
    """对标教师示例 backend-design.md §9.1：使用同一 UML 图例并排展示三种后端实现与响应式平面的包依赖关系。"""
    c = DualCanvas(1680, 940, bg="#FFFFFF")
    c.rect(0, 0, 1680, 68, fill="#F8FAFC", stroke="none", stroke_width=0, layer="under")
    c.line(0, 68, 1680, 68, stroke="#CBD5E1", stroke_width=1.5, layer="under")
    c.text(28, 14, "RBAC3 三种后端实现（Structured / DDD / FullPower + WebFlux）包依赖并排对比图", size=20, style="bold")
    c.text(28, 42, "共享同一入站纯契约 service.port.* 与纯 JDK 策略核 service.shared.* · 直观对比 JPA 直连、领域仓储依赖倒置（DIP）与满血窄协作端口", size=12, fill="#334155")

    # 统一 UML 包依赖图例
    c.rect(1135, 9, 518, 50, fill="#FFFFFF", stroke="#94A3B8", stroke_width=1.4, rx=6)
    c.text(1147, 17, "统一图例：", size=11, style="bold", fill="#0F172A")
    c.line(1212, 24, 1254, 24, stroke="#1E293B", stroke_width=1.9, dashed=True)
    c.arrow_open(1212, 24, 1254, 24, color="#1E293B", size=9.5)
    c.text(1262, 16, "包依赖 (Dependency)", size=11, style="bold", fill="#1E293B")
    stop_leg = c.arrow_hollow_triangle(1415, 24, 1465, 24, color="#1E293B", size=12.0)
    c.line(1415, 24, stop_leg[0], stop_leg[1], stroke="#1E293B", stroke_width=1.9, dashed=True)
    c.text(1473, 16, "接口实现 (Realization)", size=11, style="bold", fill="#1E293B")
    c.rect(1212, 39, 14, 12, fill="#FEF3C7", stroke="#D97706", stroke_width=1.5)
    c.text(1232, 37, "纯接口契约/端口包", size=11, style="bold", fill="#92400E")
    c.rect(1368, 39, 14, 12, fill="#EEF2FF", stroke="#4338CA", stroke_width=1.5)
    c.text(1388, 37, "纯 JDK 领域/策略包", size=11, style="bold", fill="#312E81")
    c.rect(1528, 39, 14, 12, fill="#F1F5F9", stroke="#334155", stroke_width=1.5)
    c.text(1548, 37, "基础设施适配包", size=11, style="bold", fill="#0F172A")

    def draw_pkg(x: float, y: float, w: float, h: float, pkg_name: str, lines: Sequence[str], fill: str, stroke: str) -> BoxRect:
        tab_w = min(w - 24.0, max(125.0, estimate_text_width(pkg_name, 11, "bold") + 22.0))
        c.rect(x, y, tab_w, 22, fill=fill, stroke=stroke, stroke_width=1.7, rx=3)
        c.rect(x + 2, y + 24, w, h - 22, fill="#E2E8F0", stroke="none", stroke_width=0, rx=5, layer="under")
        c.rect(x, y + 22, w, h - 22, fill="#FFFFFF", stroke=stroke, stroke_width=1.8, rx=5)
        c.rect(x, y + 22, w, 26, fill=fill, stroke=stroke, stroke_width=1.6, rx=4)
        c.text(x + 9, y + 3, "«package»", size=10, style="bold", fill=stroke)
        c.text(x + 10, y + 27, pkg_name, size=12, style="bold", fill="#0F172A")
        ly = y + 56
        for ln in lines:
            c.text(x + 12, ly, ln, size=11, style="regular", fill="#1E293B")
            ly += 20
        return BoxRect(pkg_name, x, y, w, h)

    def dep_arrow(x1: float, y1: float, x2: float, y2: float, color: str = "#1E293B") -> None:
        c.line(x1, y1, x2, y2, stroke=color, stroke_width=1.85, dashed=True)
        c.arrow_open(x1, y1, x2, y2, color=color, size=9.5)

    def real_arrow(x_from: float, y_from: float, x_to: float, y_to: float, color: str = "#1E293B") -> None:
        stop = c.arrow_hollow_triangle(x_from, y_from, x_to, y_to, color=color, size=12.5)
        c.line(x_from, y_from, stop[0], stop[1], stroke=color, stroke_width=1.85, dashed=True)

    # 顶层跨三范式共享入口与纯契约横梁
    c.rect(30, 82, 1620, 74, fill="#F8FAFC", stroke="#475569", stroke_width=1.8, rx=7)
    c.text(840, 92, "跨三范式共享协议入口与入站纯契约：com.xmu.rbac3.api.{role, constraint, auth, authz, governance, log}  --依赖-->  com.xmu.rbac3.service.port.* «interface»", size=13, style="bold", fill="#0F172A", anchor="middle")
    c.text(840, 118, "由组合根 BackendParadigmCompositionConfig 按 app.backend-strategy=structured|ddd|fullpower 切换装配；管理端治理拆分为 SessionProfile / SystemResource / DeptUser / RoleConstraint 四对高内聚服务+窄端口", size=11, fill="#334155", anchor="middle")

    # ================= 子图 1: structured =================
    c.rect(30, 174, 516, 738, fill="#F8FAFC", stroke="#475569", stroke_width=1.8, rx=8, layer="under")
    c.text(288, 186, "① Structured 结构化设计（事务脚本直连 JPA）", size=15, style="bold", fill="#0F172A", anchor="middle")

    s_port = draw_pkg(56, 224, 464, 90, "service.port.*", [
        "• RoleHierarchyGrantUseCase / ConstraintManagementUseCase",
        "• IdentitySessionUseCase / ExternalDirectoryUseCase «interface»",
    ], "#FEF3C7", "#D97706")
    s_svc = draw_pkg(56, 352, 464, 130, "service.structured", [
        "• StructuredRoleHierarchyGrantService (重事务脚本)",
        "• StructuredConstraintManagementService / IdentitySessionService",
        "• 在同一方法内线性编排快检、L2/L3 锁、JPA 读写与策略调用",
    ], "#EFF6FF", "#1D4ED8")
    s_shared = draw_pkg(56, 520, 464, 110, "service.shared.{role, constraint, policy}", [
        "• RbacDerivationAlgorithms | ConstraintEvaluatorRegistry (OCP)",
        "• OperatorPrivilegeCeilingPolicy | StaticConstraintCompliancePolicy",
    ], "#EEF2FF", "#4338CA")
    s_jpa = draw_pkg(56, 670, 464, 130, "infrastructure.persistence.{repository, entity, adapter.shared}", [
        "• Spring Data JPA: RoleJpaRepository / UserJpaRepository ...",
        "• RbacSnapshotPersistenceLoader | HmacIntegrityPersistenceSupport",
        "• 特点：业务层直接依赖 JPA 仓储与数据实体（无领域仓储倒置层）",
    ], "#F1F5F9", "#334155")
    c.rect(56, 822, 464, 68, fill="#EFF6FF", stroke="#1D4ED8", stroke_width=1.5, rx=5)
    c.text(288, 834, "依赖方向总结：service.structured 同时向下直接依赖", size=12, style="bold", fill="#1E3A8A", anchor="middle")
    c.text(288, 858, "service.shared 纯策略 与 Spring Data JPA 基础设施（无 DIP 隔离）", size=11, fill="#1E293B", anchor="middle")

    real_arrow(288, s_svc.y, 288, s_port.y2)
    dep_arrow(220, s_svc.y2, 220, s_shared.y)
    dep_arrow(430, s_svc.y2, 430, s_jpa.y)

    # ================= 子图 2: ddd =================
    c.rect(568, 174, 516, 738, fill="#F8FAFC", stroke="#1D4ED8", stroke_width=1.9, rx=8, layer="under")
    c.text(826, 186, "② DDD 领域驱动设计（纯内存聚合 + 仓储端口 DIP）", size=15, style="bold", fill="#1D4ED8", anchor="middle")

    d_port = draw_pkg(594, 224, 464, 90, "service.port.*", [
        "• 与范式一 100% 共享同一组入站 UseCase 契约与异常码",
        "• 满足里氏替换原则（LSP），共享契约测试基类直接复用",
    ], "#FEF3C7", "#D97706")
    d_app = draw_pkg(594, 348, 464, 112, "service.ddd.application", [
        "• DddRoleHierarchyService / DddIdentitySessionService ...",
        "• 仅管 @Transactional、调仓储装载纯聚合、协调跨聚合共享策略",
    ], "#EFF6FF", "#1D4ED8")
    d_dom = draw_pkg(594, 494, 464, 146, "service.ddd.domain [100% 纯 JDK · 零 UseCase DTO]", [
        "• 纯内存聚合根：RoleHierarchyGraph / UserAccountAggregate ...",
        "• 领域仓储端口：DddRoleHierarchyRepository 等 6 个 «interface»",
        "• 聚合根不持有任何仓储引用，专注守护图无环与会话不变量",
        "• 复用 service.shared.* 纯领域策略与多态约束引擎",
    ], "#EEF2FF", "#4338CA")
    d_adp = draw_pkg(594, 676, 464, 124, "infrastructure.persistence.adapter.ddd", [
        "• 单一职责适配器：JpaDddRoleConstraintAdapter / Account / Session / Dir",
        "• 反向实现 service.ddd.domain 中的 Ddd*Repository 接口（DIP！）",
        "• 内部封装 Spring Data JPA、L2/L3 悲观锁与三表 HMAC 验签",
    ], "#F1F5F9", "#334155")
    c.rect(594, 822, 464, 68, fill="#EEF2FF", stroke="#4338CA", stroke_width=1.5, rx=5)
    c.text(826, 834, "依赖方向总结：infrastructure.adapter.ddd --实现--> ddd.domain", size=12, style="bold", fill="#312E81", anchor="middle")
    c.text(826, 858, "严格达成依赖倒置（DIP）：ddd.application 与 domain 零基础设施依赖", size=11, fill="#1E293B", anchor="middle")

    real_arrow(826, d_app.y, 826, d_port.y2)
    dep_arrow(826, d_app.y2, 826, d_dom.y)
    real_arrow(826, d_adp.y, 826, d_dom.y2, color="#1D4ED8")

    # ================= 子图 3: fullpower + WebFlux =================
    c.rect(1106, 174, 544, 738, fill="#F8FAFC", stroke="#7C3AED", stroke_width=1.9, rx=8, layer="under")
    c.text(1378, 186, "③ FullPower 满血模型（窄协作端口 + WebFlux/R2DBC）", size=15, style="bold", fill="#6D28D9", anchor="middle")

    f_app = draw_pkg(1130, 224, 242, 118, "fullpower.application", [
        "• 薄 *Service (仅事务+审计)",
        "• *CatalogService (集合加载",
        "  与 reattachCollaborators)",
    ], "#FAF5FF", "#7C3AED")
    f_reac = draw_pkg(1386, 224, 240, 118, "api.reactive & fullpower.reactive", [
        "• RouterConfig + QueryHandler",
        "• FullPowerReactiveQueryService",
        "• 9 项高频只读 Mono 流 (:8082)",
    ], "#FEF3C7", "#D97706")

    f_dom = draw_pkg(1130, 380, 496, 152, "service.fullpower.domain [满血对象 + transient 窄协作端口]", [
        "• FullPowerRoleHierarchy / FullPowerRole / FullPowerUserSession",
        "• 持 transient FullPower*Collaborators (序列化自动剥离窄端口)",
        "• 接口隔离窄端口：FullPowerRolePersistencePort «interface»",
        "  FullPowerComplianceGateway / AccountPort / SessionPort «interface»",
    ], "#FAF5FF", "#7C3AED")

    f_rport = draw_pkg(1386, 566, 240, 96, "fullpower.reactive 窄端口", [
        "• FullPowerReactiveSessionPort",
        "• FullPowerReactiveReadPort",
    ], "#FEF3C7", "#D97706")
    f_jpa = draw_pkg(1130, 566, 242, 234, "adapter.fullpower (MVC JPA)", [
        "• JpaFullPowerRoleConstraint",
        "• JpaFullPowerAccountAdapter",
        "• JpaFullPowerSessionAdapter",
        "• JpaFullPowerDirectoryAdapter",
        "• 实现 fullpower.domain",
        "  窄持久化端口 (ISP + DIP)",
    ], "#F1F5F9", "#334155")
    f_r2dbc = draw_pkg(1386, 688, 240, 116, "adapter.reactive & security", [
        "• R2dbcFullPowerAdapter",
        "• ReactiveSessionAuthzResolver",
        "  (零阻塞 R2DBC 连接池)",
    ], "#FFFBEB", "#D97706")

    c.rect(1130, 822, 496, 68, fill="#FAF5FF", stroke="#7C3AED", stroke_width=1.5, rx=5)
    c.text(1378, 834, "依赖方向总结：满血对象经窄协作者自主完成校验与持久化委派；", size=12, style="bold", fill="#5B21B6", anchor="middle")
    c.text(1378, 858, "WebFlux 平面零二次 I/O 复用 FullPowerUserSession 纯函数判定权限", size=11, fill="#1E293B", anchor="middle")

    dep_arrow(1251, f_app.y2, 1251, f_dom.y)
    dep_arrow(1445, f_reac.y2, 1445, f_dom.y)
    dep_arrow(1555, f_reac.y2, 1555, f_rport.y)
    real_arrow(1251, f_jpa.y, 1251, f_dom.y2, color="#7C3AED")
    real_arrow(1506, f_r2dbc.y, 1506, f_rport.y2, color="#D97706")

    c.save(OUTPUT_DIR / "package-paradigms-rbac3.svg", OUTPUT_DIR / "package-paradigms-rbac3.png")


def build_derivation_chain_diagram() -> None:
    """对标设计文档审查 §2 领域模型：聚焦展示『直接指派角色 -> 会话激活直接角色 -> 角色继承闭包 -> 有效 UI 权限 -> API 操作』五步推导链。"""
    c = DualCanvas(1640, 620, bg="#FFFFFF")
    c.rect(0, 0, 1640, 68, fill="#F8FAFC", stroke="none", stroke_width=0, layer="under")
    c.line(0, 68, 1640, 68, stroke="#CBD5E1", stroke_width=1.5, layer="under")
    c.text(28, 14, "RBAC3 会话有效角色与单轨 UI -> API 权限五步实时推导聚焦图", size=20, style="bold")
    c.text(28, 42, "严格区分『可勾选激活的直接指派角色』与『沿启用继承边自动派生的只读继承角色』 · 禁止角色直绑后端 API 的双轨重复赋权", size=12, fill="#334155")

    # 右上角图例
    c.rect(1140, 10, 472, 48, fill="#FFFFFF", stroke="#94A3B8", stroke_width=1.4, rx=6)
    c.rect(1154, 19, 14, 12, fill="#EFF6FF", stroke="#1D4ED8", stroke_width=1.6)
    c.text(1174, 17, "持久化权威事实 (仅存直接关系)", size=11, style="bold", fill="#1E3A8A")
    c.rect(1388, 19, 14, 12, fill="#EEF2FF", stroke="#4338CA", stroke_width=1.6)
    c.text(1408, 17, "运行期纯函数实时派生集", size=11, style="bold", fill="#312E81")
    c.rect(1154, 38, 14, 12, fill="#FEF2F2", stroke="#DC2626", stroke_width=1.6)
    c.text(1174, 36, "违规/停用断路阻断守卫 (Fail-closed)", size=11, style="bold", fill="#991B1B")

    stages = [
        (36, 106, 286, 282, "步骤 1：直接指派启用角色", "AssignedRoles(user) [持久化]", "#EFF6FF", "#1D4ED8", [
            "• 来源：sys_user_role (逐行验 HMAC)",
            "• 前提：用户 ACTIVE 且角色 ENABLED",
            "• 静态守卫：SSD / STATIC_CO /",
            "  USER_ROLE_COUNT / ROLE_HOLDER",
            "• 仅由管理员在部门准入与委派",
            "  权限上界内显式授予或撤销",
        ]),
        (356, 106, 286, 282, "步骤 2：会话激活直接角色", "ActiveDirectRoles(session) [持久化]", "#EFF6FF", "#1D4ED8", [
            "• 来源：sys_session_active_role",
            "• 铁律：必须是步骤 1 直接指派集",
            "  的子集（呈现可交互勾选框）",
            "• 严禁跳过父角色单独勾选激活",
            "  未经直接指派的继承子角色！",
            "• 动态守卫：DSD / DYNAMIC_CO /",
            "  SESSION_ROLE_COUNT (冲突返 403)",
        ]),
        (676, 106, 288, 282, "步骤 3：全局启用继承闭包", "EffectiveRoles(session) [实时派生]", "#EEF2FF", "#4338CA", [
            "• 沿全局 DAG sys_role_hierarchy",
            "  (senior -> junior) 求传递闭包",
            "• 继承所得角色在界面标为只读",
            "  『继承获得』，不落会话激活表",
            "• 断路语义：任一中间角色 DISABLED",
            "  时，经该节点的下游路径立即截断",
            "• 冲突态会话有效闭包强制置为空集",
        ]),
        (998, 106, 286, 282, "步骤 4：目标系统有效 UI 权限", "EffectiveUI(session, sys) [实时派生]", "#EEF2FF", "#4338CA", [
            "• 来源：sys_role_ui_resource [HMAC]",
            "• 树根守卫：必须有效拥有目标系统",
            "  唯一顶层入口节点 LOGIN",
            "• 祖先链守卫：从 LOGIN 到目标",
            "  MENU/BUTTON 整条祖先链均启用",
            "• DIRECTORY 目录节点仅作树分组，",
            "  禁止直接勾选赋权或绑定接口",
        ]),
        (1318, 106, 286, 282, "步骤 5：自动推导受控 API 操作", "EffectiveAPI(session, sys) [实时派生]", "#ECFDF5", "#059669", [
            "• 唯一推导源：sys_ui_api_mapping",
            "  (同系统 MENU/BUTTON <-> API)",
            "• 得出获准调用的 PROTECTED 接口",
            "  operationId 集合 (含课程 80 路由)",
            "• 外层 SecurityFilter / 课程同源",
            "  网关按此集合执行默认拒绝守门",
        ]),
    ]

    boxes: List[BoxRect] = []
    for x, y, w, h, title, sub, hfill, stroke, bullets in stages:
        b = BoxRect(title, x, y, w, h)
        for prev in boxes:
            if rects_overlap(prev, b, min_gap=18.0):
                raise AssertionError(f"推导链阶段框重叠: {prev.id} vs {b.id}")
        boxes.append(b)
        c.rect(x + 3, y + 3, w, h, fill="#E2E8F0", stroke="none", stroke_width=0, rx=7, layer="under")
        c.rect(x, y, w, h, fill="#FFFFFF", stroke=stroke, stroke_width=2.0, rx=7)
        c.rect(x, y, w, 54, fill=hfill, stroke=stroke, stroke_width=1.9, rx=7)
        c.text(x + 12, y + 8, title, size=14, style="bold", fill="#0F172A")
        c.text(x + 12, y + 31, sub, size=11, style="bold", fill=stroke)
        by = y + 66
        for bl in bullets:
            c.text(x + 12, by, bl, size=11, style="regular", fill="#1E293B")
            by += 28

    for idx in range(len(boxes) - 1):
        x1 = boxes[idx].x2
        x2 = boxes[idx + 1].x
        ym = 247.0
        c.line(x1 + 2, ym, x2 - 2, ym, stroke="#0F172A", stroke_width=2.2)
        c.arrow_filled(x1 + 2, ym, x2 - 2, ym, color="#0F172A", size=11.0)

    # 底部对比图注框：直接指派角色 vs 继承所得角色 + 作用域增量缓存键关联
    c.rect(36, 422, 780, 168, fill="#FFFBEB", stroke="#D97706", stroke_width=1.8, rx=7)
    c.text(54, 434, "核心概念辨析：直接指派角色（Direct Role） vs 继承所得角色（Inherited Role）", size=14, style="bold", fill="#92400E")
    c.text(54, 464, "1. 授予与存储位置不同：直接角色保存在 sys_user_role，会话激活表 sys_session_active_role 只记录已勾选的直接角色 ID；", size=12, fill="#1E293B")
    c.text(54, 490, "   继承角色由全局启用 DAG 动态展开，绝不冗余写入用户角色表或会话激活表，避免改图时全库级联重写。", size=12, fill="#1E293B")
    c.text(54, 518, "2. 会话切换可控性不同：用户在右上角或 403 冲突自救弹窗中只能勾选/取消直接角色；取消某父角色即一并卸下其派生子角色。", size=12, fill="#1E293B")
    c.text(54, 546, "3. 约束评估口径精细区分：SESSION_ROLE_COUNT 统计步骤 2 直接激活角色数；SSD / DSD / 共现约束统一步骤 3 展开闭包角色集。", size=12, style="bold", fill="#78350F")

    c.rect(844, 422, 760, 168, fill="#FEF2F2", stroke="#DC2626", stroke_width=1.8, rx=7)
    c.text(862, 434, "增量缓存与实时断路一致性保障（SessionAuthorizationPolicy + ScopedAuthzSnapshotCache）", size=14, style="bold", fill="#991B1B")
    c.text(862, 464, "• 作用域缓存键：rbac:authz:v2:{sys}:{sid}:tv{tokenVer}:sv{sessionVer}:sgv{sysGrantVer}:rc{activeDirectClosureDigest}", size=11, style="mono", fill="#0F172A")
    c.text(862, 492, "• 精确失效（NFR-03）：修改下级角色 R_junior 的 UI 赋权或上游继承边时，仅递增 R_junior 及其启用祖先角色的 closure_version；", size=12, fill="#1E293B")
    c.text(862, 518, "  激活了祖先角色的会话因 rc 摘要变化自动重算步骤 3~5，未涉及该子图的其他在线会话 Redis 缓存 100% 保持命中！", size=12, fill="#1E293B")
    c.text(862, 546, "• Fail-closed：HMAC 失配返 503 DATA_INTEGRITY_*；DB 断连返 503 AUTHORIZATION_STATE_UNAVAILABLE。", size=11, style="bold", fill="#991B1B")

    c.save(OUTPUT_DIR / "derivation-chain-rbac3.svg", OUTPUT_DIR / "derivation-chain-rbac3.png")


def build_domain_model() -> None:
    b = ClassDiagramBuilder(
        "RBAC3 核心概念领域模型类图 (RBAC0 + RBAC1 全局继承 DAG + RBAC2 六类参数化约束)",
        "严格采用标准领域构造型 «Aggregate Root» / «Value Object» / «Domain Policy» · 锚定 service.ddd.domain 与 service.shared",
        width=1620,
        height=980,
    )

    b.add_class(UmlClassSpec(
        "acct", 40, 95, 345, "UserAccountAggregate", "«Aggregate Root»",
        attrs=[
            "- id: long",
            "- subject: String",
            "- username: String",
            "- departmentId: long",
            "- status: AccountStatus",
            "- tokenVersion: long",
            "- failedLoginCount: int",
        ],
        methods=[
            "+ verifyLoginEligibility(now: Instant): void",
            "+ recordFailedAttempt(now: Instant): boolean",
            "+ changePassword(newHash: String): void",
        ],
        header_fill="#EFF6FF", border="#1D4ED8",
    ))

    b.add_class(UmlClassSpec(
        "sess", 40, 395, 345, "UserSessionAggregate", "«Aggregate Root»",
        attrs=[
            "- sessionId: long",
            "- systemCode: String",
            "- status: SessionStatus",
            "- sessionVersion: long",
            "- conflict: boolean",
        ],
        methods=[
            "+ replaceActiveDirectRoles(roleIds: Set<Long>): void",
            "+ isApiOperationAllowed(opId: String): boolean",
            "+ mergedEffectivePermissions(): List<String>",
        ],
        header_fill="#EFF6FF", border="#1D4ED8",
    ))

    b.add_class(UmlClassSpec(
        "opctx", 40, 660, 345, "OperatorContext", "«Value Object»",
        attrs=[
            "+ userId: long",
            "+ subject: String",
            "+ departmentPath: String",
            "+ rootDepartmentOperator: boolean",
            "+ effectiveSuperAdmin: boolean",
        ],
        methods=[
            "+ managesDepartmentPath(path: String): boolean",
        ],
        header_fill="#F8FAFC", border="#475569",
    ))

    b.add_class(UmlClassSpec(
        "graph", 485, 95, 390, "RoleHierarchyGraph", "«Aggregate Root»",
        attrs=[
            "- adjacency: Map<Long, Set<Long>>",
        ],
        methods=[
            "+ failFastRejectSelfLoopOnAdd(s: long, j: long): void",
            "+ requireRole(roleId: long): DomainRoleNode",
            "+ enabledRoleIds(): Set<Long>",
            "+ addEdge(seniorId: long, juniorId: long): Set<Long>",
            "+ removeEdge(seniorId: long, juniorId: long): Set<Long>",
        ],
        header_fill="#EEF2FF", border="#4338CA", is_center_focus=True,
    ))

    b.add_class(UmlClassSpec(
        "rnode", 485, 365, 390, "DomainRoleNode", "«Value Object»",
        attrs=[
            "+ id: long",
            "+ code: String",
            "+ status: RoleStatus",
            "+ builtin: boolean",
            "+ closureVersion: long",
            "+ version: long",
        ],
        methods=[
            "+ isEnabled(): boolean",
        ],
        header_fill="#F8FAFC", border="#475569",
    ))

    b.add_class(UmlClassSpec(
        "grant", 485, 635, 390, "RoleSystemGrantAggregate", "«Aggregate Root»",
        attrs=[
            "- roleId: long",
            "- roleCode: String",
            "- builtin: boolean",
            "- systemCode: String",
            "- directUiIds: Set<Long>",
        ],
        methods=[
            "+ strongEtag(): String",
            "+ replaceDirectGrants(ifMatch, uiIds): Set<Long>",
        ],
        header_fill="#EEF2FF", border="#4338CA",
    ))

    b.add_class(UmlClassSpec(
        "crule", 985, 95, 585, "ConstraintRuleAggregate", "«Aggregate Root»",
        attrs=[
            "- id: Long",
            "- systemCode: String",
            "- code: String",
            "- minCount: Integer",
            "- maxCount: Integer",
            "- enabled: boolean",
        ],
        methods=[
            "+ validateWithEngine(engine: ConstraintRuleEngine): void",
            "+ enable(): void",
            "+ disable(): void",
            "+ assertDeletable(): void",
        ],
        header_fill="#ECFDF5", border="#059669",
    ))

    b.add_class(UmlClassSpec(
        "ckey", 985, 375, 275, "ConstraintKey", "«Value Object»",
        attrs=[
            "+ dimension: ConstraintDimension",
            "+ kind: ConstraintKind",
            "+ scope: String",
        ],
        methods=[
            "+ switchCategory(): String",
        ],
        header_fill="#F8FAFC", border="#475569",
    ))

    b.add_class(UmlClassSpec(
        "sysctx", 1295, 375, 275, "ConstraintOwner", "«Value Object»",
        attrs=[
            "- id: long (0 = 全局)",
            "- code: String (_global / 系统编码)",
            "- name: String",
        ],
        methods=[
            "+ from(system): ConstraintOwner",
        ],
        header_fill="#ECFDF5", border="#059669",
    ))

    b.add_class(UmlClassSpec(
        "pol_sess", 985, 575, 585, "SessionAuthorizationPolicy", "«Domain Policy»",
        attrs=[],
        methods=[
            "+ deriveSessionSnapshot(inputs: AuthoritativeSessionInputs): CachedSessionAuthzSnapshot",
        ],
        header_fill="#FEF3C7", border="#D97706",
    ))

    b.add_class(UmlClassSpec(
        "pol_comp", 985, 725, 585, "StaticConstraintCompliancePolicy", "«Domain Policy»",
        attrs=[],
        methods=[
            "+ assertAllEnabledSystemsCompliant(snap: GlobalComplianceSnapshot, adj: Map, ...): void",
        ],
        header_fill="#FEF3C7", border="#D97706",
    ))

    b.add_class(UmlClassSpec(
        "pol_ceil", 485, 845, 390, "OperatorPrivilegeCeilingPolicy", "«Domain Policy»",
        attrs=[],
        methods=[
            "+ assertHierarchyDeltaWithinOperatorCeiling(...): void",
        ],
        header_fill="#FEF3C7", border="#D97706",
    ))

    # 关联与依赖关系
    b.add_relation("acct", "sess", "association", ("bottom", 0.5), ("top", 0.5), role_name="sessions", multiplicity="0..*")
    b.add_relation("acct", "rnode", "association", ("right", 0.72), ("left", 0.25), waypoints=[(435, 265), (435, 415)], role_name="assignedRoles", multiplicity="0..*")
    b.add_relation("sess", "rnode", "association", ("right", 0.42), ("left", 0.58), role_name="activeDirectRoles", multiplicity="0..*")
    b.add_relation("graph", "rnode", "association", ("bottom", 0.5), ("top", 0.5), role_name="rolesById", multiplicity="1..*")
    b.add_relation("rnode", "grant", "association", ("bottom", 0.5), ("top", 0.5), role_name="systemGrants", multiplicity="0..*")
    b.add_relation("crule", "ckey", "association", ("bottom", 0.22), ("top", 0.5), role_name="key", multiplicity="1")
    b.add_relation("sysctx", "crule", "association", ("top", 0.5), ("bottom", 0.78), role_name="rules", multiplicity="0..*")
    b.add_relation("pol_sess", "sess", "dependency", ("left", 0.35), ("right", 0.80), waypoints=[(930, 608), (930, 595), (440, 595), (440, 558)])
    b.add_relation("pol_comp", "crule", "dependency", ("right", 0.5), ("right", 0.5), waypoints=[(1600, 773), (1600, 210)])
    b.add_relation("pol_ceil", "opctx", "dependency", ("left", 0.5), ("bottom", 0.5), waypoints=[(212, 892)])
    b.add_relation("pol_ceil", "grant", "dependency", ("top", 0.5), ("bottom", 0.5))

    b.finish("domain-model-rbac3")


def build_ocp_constraint_class_diagram() -> None:
    b = ClassDiagramBuilder(
        "RBAC2 双维度六类（11 种 scope）多态约束引擎 UML 类图（达成 OCP 开闭原则）",
        "锚定 ConstraintRuleEngine / ConstraintEvaluatorRegistry / 11 个具体评估器 · 扩展评估器时保留既有调用流程",
        width=1640,
        height=920,
    )

    b.add_class(UmlClassSpec(
        "engine_if", 570, 82, 500, "ConstraintRuleEngine", "«interface»",
        attrs=[],
        methods=[
            "+ getRequired(key: ConstraintKey): ConstraintEvaluator",
            "+ registeredKeys(): Set<ConstraintKey>",
            "+ validateRuleDefinition(spec: ConstraintRuleSpec): void",
            "+ evaluateRules(switches: Set, rules: Collection, ...): List",
        ],
        header_fill="#FEF3C7", border="#D97706",
    ))

    b.add_class(UmlClassSpec(
        "registry", 555, 295, 530, "ConstraintEvaluatorRegistry", None,
        attrs=[],
        methods=[
            "+ ConstraintEvaluatorRegistry(discovered: List<ConstraintEvaluator>)",
            "+ getRequired(key: ConstraintKey): ConstraintEvaluator",
            "+ validateRuleDefinition(spec: ConstraintRuleSpec): void",
            "+ evaluateRules(switches: Set, rules: Collection, ...): List",
        ],
        header_fill="#EEF2FF", border="#4338CA", is_center_focus=True,
    ))

    b.add_class(UmlClassSpec(
        "ckey", 45, 88, 410, "ConstraintKey", "«Value Object»",
        attrs=[
            "+ dimension: ConstraintDimension",
            "+ kind: ConstraintKind",
            "+ scope: String",
        ],
        methods=[
            "+ switchCategory(): String",
        ],
        header_fill="#F8FAFC", border="#475569",
    ))

    b.add_class(UmlClassSpec(
        "cspec", 45, 315, 410, "ConstraintRuleSpec", "«Value Object»",
        attrs=[
            "+ code: String",
            "+ minCount: Integer",
            "+ maxCount: Integer",
            "+ enabled: boolean",
            "+ roleMembers: List<RoleMemberSpec>",
            "+ uiMembers: List<UiMemberSpec>",
        ],
        methods=[],
        header_fill="#F8FAFC", border="#475569",
    ))

    b.add_class(UmlClassSpec(
        "eval_ctx", 1180, 295, 415, "ConstraintEvaluationContext", "«Value Object»",
        attrs=[
            "+ systemCode: String",
            "+ roleClosuresByRoleId: Map<Long, Set<Long>>",
            "+ userEffectiveRolesByUserId: Map<Long, Set<Long>>",
            "+ sessionEffectiveRoleIds: Set<Long>",
            "+ roleEffectiveUiIdsByRoleId: Map<Long, Set<Long>>",
        ],
        methods=[],
        header_fill="#F8FAFC", border="#475569",
    ))

    b.add_class(UmlClassSpec(
        "eval_if", 555, 520, 530, "ConstraintEvaluator", "«interface»",
        attrs=[],
        methods=[
            "+ supportedKey(): ConstraintKey",
            "+ phase(): EnforcementPhase",
            "+ validateDefinition(spec: ConstraintRuleSpec): void",
            "+ evaluate(rule: ConstraintRuleSpec, ctx: ConstraintEvaluationContext): List",
        ],
        header_fill="#FEF3C7", border="#D97706",
    ))

    b.add_class(UmlClassSpec(
        "ur_card", 35, 735, 365, "RoleHolderCountEvaluator (+2 基数)", None,
        attrs=["- KEY: USER_ROLE / CARDINALITY"],
        methods=[
            "+ supportedKey(): ConstraintKey",
            "+ evaluate(rule, ctx): List",
            "// 同组: UserRoleCount / SessionRoleCount",
        ],
        header_fill="#EFF6FF", border="#1D4ED8",
    ))

    b.add_class(UmlClassSpec(
        "ur_mutex_co", 435, 735, 375, "SsdMutualExclusionEvaluator (+3 互斥/共现)", None,
        attrs=["- KEY: USER_ROLE / MUTEX & CO_OCCURRENCE"],
        methods=[
            "+ supportedKey(): ConstraintKey",
            "+ evaluate(rule, ctx): List",
            "// 同组: DsdMutex / StaticCo / DynamicCo",
        ],
        header_fill="#EFF6FF", border="#1D4ED8",
    ))

    b.add_class(UmlClassSpec(
        "rp_all", 840, 735, 380, "UiMutualExclusionEvaluator (+3 角色权限)", None,
        attrs=["- KEY: ROLE_PERMISSION / 4 种 scope"],
        methods=[
            "+ supportedKey(): ConstraintKey",
            "+ evaluate(rule, ctx): List",
            "// 同组: RolePermCount / PermRoleCount / UiCo",
        ],
        header_fill="#ECFDF5", border="#059669",
    ))

    b.add_class(UmlClassSpec(
        "ext_12", 1250, 735, 355, "TwelfthEvenClosureEvaluator", None,
        attrs=["- KEY: EVEN_CLOSURE_ROLE_COUNT"],
        methods=[
            "+ supportedKey(): ConstraintKey",
            "+ validateDefinition(spec): void",
            "+ evaluate(rule, ctx): List",
        ],
        header_fill="#FAF5FF", border="#7C3AED", dashed=True,
    ))

    b.add_relation("registry", "engine_if", "realization", ("top", 0.5), ("bottom", 0.5))
    b.add_relation("registry", "eval_if", "association", ("bottom", 0.5), ("top", 0.5), role_name="evaluatorsByKey", multiplicity="1..*")
    b.add_relation("cspec", "ckey", "association", ("top", 0.5), ("bottom", 0.5), role_name="key", multiplicity="1")
    b.add_relation("registry", "ckey", "dependency", ("left", 0.22), ("right", 0.72), waypoints=[(505, 330), (505, 198)])
    b.add_relation("registry", "cspec", "dependency", ("left", 0.65), ("right", 0.35))
    b.add_relation("registry", "eval_ctx", "dependency", ("right", 0.5), ("left", 0.45))

    b.add_relation("ur_card", "eval_if", "realization", ("top", 0.5), ("bottom", 0.15), waypoints=[(217, 690), (634, 690)])
    b.add_relation("ur_mutex_co", "eval_if", "realization", ("top", 0.5), ("bottom", 0.38), waypoints=[(622, 705), (756, 705)])
    b.add_relation("rp_all", "eval_if", "realization", ("top", 0.5), ("bottom", 0.62), waypoints=[(1030, 705), (883, 705)])
    b.add_relation("ext_12", "eval_if", "realization", ("top", 0.5), ("bottom", 0.85), waypoints=[(1427, 690), (1005, 690)])

    b.finish("class-ocp-constraint-engine")


def build_hierarchy_structured_class() -> None:
    b = ClassDiagramBuilder(
        "范式一（structured 结构化设计）：角色继承与赋权协作类图",
        "以 StructuredRoleHierarchyGrantService 为几何与视觉中心 · 重事务脚本直接编排 JPA 仓储、快照加载器与无状态策略",
        width=1600,
        height=900,
    )

    b.add_class(UmlClassSpec(
        "uc", 560, 80, 480, "RoleHierarchyGrantUseCase", "«interface»",
        attrs=[],
        methods=[
            "+ getGlobalRoleHierarchy(): GlobalRoleHierarchyResult",
            "+ addRoleInheritance(cmd: AddRoleInheritanceCommand): void",
            "+ removeRoleInheritance(cmd: RemoveRoleInheritanceCommand): void",
            "+ replaceRoleSystemGrants(cmd: ReplaceRoleUiGrantsCommand): Result",
        ],
        header_fill="#FEF3C7", border="#D97706",
    ))

    # 中心 Service
    b.add_class(UmlClassSpec(
        "svc", 520, 330, 560, "StructuredRoleHierarchyGrantService", None,
        attrs=[],
        methods=[
            "+ getGlobalRoleHierarchy(): GlobalRoleHierarchyResult",
            "+ addRoleInheritance(cmd: AddRoleInheritanceCommand): void",
            "+ removeRoleInheritance(cmd: RemoveRoleInheritanceCommand): void",
            "+ getRoleSystemGrants(roleId: long, systemCode: String): Result",
            "+ replaceRoleSystemGrants(cmd: ReplaceRoleUiGrantsCommand): Result",
            "- requireRole(roleId: long): RoleEntity",
        ],
        header_fill="#EFF6FF", border="#1D4ED8", is_center_focus=True,
    ))

    # 左侧：操作者、审计端口、纯算法
    b.add_class(UmlClassSpec(
        "op_prov", 40, 260, 385, "CurrentOperatorProvider", "«interface»",
        attrs=[],
        methods=["+ requireCurrentOperator(): OperatorContext"],
        header_fill="#F8FAFC", border="#475569",
    ))
    b.add_class(UmlClassSpec(
        "audit_rec", 40, 415, 385, "MutationAuditRecorder", "«interface»",
        attrs=[],
        methods=["+ recordMutation(targetId: String, summary: String, ...): void"],
        header_fill="#F8FAFC", border="#475569",
    ))
    b.add_class(UmlClassSpec(
        "alg", 40, 575, 385, "RbacDerivationAlgorithms", None,
        attrs=[],
        methods=[
            "+ wouldCreateCycle(adj: Map, s: long, j: long): boolean",
            "+ computeAffectedSelfAndAncestors(...): Set<Long>",
        ],
        header_fill="#EEF2FF", border="#4338CA",
    ))

    # 右侧：JPA 仓储与持久化加载组件
    b.add_class(UmlClassSpec(
        "role_repo", 1175, 235, 385, "RoleJpaRepository", "«interface»",
        attrs=[],
        methods=[
            "+ findById(id: Long): Optional<RoleEntity>",
            "+ findByIdForUpdate(id: Long): Optional<RoleEntity>",
        ],
        header_fill="#F8FAFC", border="#475569",
    ))
    b.add_class(UmlClassSpec(
        "hier_repo", 1175, 405, 385, "RoleHierarchyJpaRepository", "«interface»",
        attrs=[],
        methods=[
            "+ existsById(key: EdgeKey): boolean",
            "+ saveAndFlush(edge: RoleHierarchyEntity): Entity",
        ],
        header_fill="#F8FAFC", border="#475569",
    ))
    b.add_class(UmlClassSpec(
        "loader", 1175, 575, 385, "RbacSnapshotPersistenceLoader", None,
        attrs=[],
        methods=[
            "+ lockAndBumpGlobalGrantVersion(): long",
            "+ lockForRoleSystemGrants(sys, roleId): void",
            "+ bumpAffectedRoleClosureVersions(...): Set<Long>",
        ],
        header_fill="#F1F5F9", border="#334155",
    ))

    # 下方：两个无状态共享策略与 HMAC 组件
    b.add_class(UmlClassSpec(
        "ceil", 120, 740, 440, "OperatorPrivilegeCeilingPolicy", "«Domain Policy»",
        attrs=[],
        methods=[
            "+ assertRootDepartmentOperator(actor): void",
            "+ assertDeltaUiWithinOperatorCeiling(...): void",
            "+ assertHierarchyDeltaWithinOperatorCeiling(...): void",
        ],
        header_fill="#FEF3C7", border="#D97706",
    ))
    b.add_class(UmlClassSpec(
        "comp", 610, 740, 450, "StaticConstraintCompliancePolicy", "«Domain Policy»",
        attrs=[],
        methods=[
            "+ assertAllEnabledSystemsCompliant(snap, adj, ...): void",
        ],
        header_fill="#FEF3C7", border="#D97706",
    ))
    b.add_class(UmlClassSpec(
        "hmac", 1110, 740, 450, "HmacIntegrityPersistenceSupport", None,
        attrs=[],
        methods=[
            "+ loadVerifiedDirectGrantsBySystem(sysId): Map",
            "+ buildSignedRoleUiGrant(sysId, roleId, uiId, now): Entity",
        ],
        header_fill="#F1F5F9", border="#334155",
    ))

    b.add_relation("svc", "uc", "realization", ("top", 0.5), ("bottom", 0.5))
    b.add_relation("svc", "op_prov", "association", ("left", 0.22), ("right", 0.5), waypoints=[(475, 375), (475, 305)], role_name="operatorProvider")
    b.add_relation("svc", "audit_rec", "association", ("left", 0.52), ("right", 0.5), role_name="auditRecorder")
    b.add_relation("svc", "alg", "dependency", ("left", 0.82), ("right", 0.5), waypoints=[(475, 500), (475, 630)])

    b.add_relation("svc", "role_repo", "association", ("right", 0.22), ("left", 0.5), waypoints=[(1125, 375), (1125, 290)], role_name="roleRepo")
    b.add_relation("svc", "hier_repo", "association", ("right", 0.52), ("left", 0.5), role_name="hierarchyRepo")
    b.add_relation("svc", "loader", "association", ("right", 0.82), ("left", 0.5), waypoints=[(1125, 500), (1125, 635)], role_name="snapshotLoader")

    b.add_relation("svc", "ceil", "association", ("bottom", 0.20), ("top", 0.72), waypoints=[(632, 708), (437, 708)], role_name="ceilingPolicy")
    b.add_relation("svc", "comp", "association", ("bottom", 0.55), ("top", 0.5), role_name="compliancePolicy")
    b.add_relation("svc", "hmac", "association", ("bottom", 0.85), ("top", 0.12), waypoints=[(996, 708), (1164, 708)], role_name="hmacSupport")

    b.finish("class-hierarchy-structured")


def build_hierarchy_ddd_class() -> None:
    b = ClassDiagramBuilder(
        "范式二（ddd 领域驱动设计）：角色继承与赋权协作类图",
        "以 DddRoleHierarchyService 为中心 · 纯内存聚合根 RoleHierarchyGraph 内聚判环与闭包演进 · 单一职责领域仓储隔离持久化",
        width=1600,
        height=900,
    )

    b.add_class(UmlClassSpec(
        "uc", 560, 78, 480, "RoleHierarchyGrantUseCase", "«interface»",
        attrs=[],
        methods=[
            "+ getGlobalRoleHierarchy(): GlobalRoleHierarchyResult",
            "+ addRoleInheritance(cmd: AddRoleInheritanceCommand): void",
            "+ removeRoleInheritance(cmd: RemoveRoleInheritanceCommand): void",
            "+ replaceRoleSystemGrants(cmd: ReplaceRoleUiGrantsCommand): Result",
        ],
        header_fill="#FEF3C7", border="#D97706",
    ))

    b.add_class(UmlClassSpec(
        "svc", 535, 330, 530, "DddRoleHierarchyService", None,
        attrs=[],
        methods=[
            "+ getGlobalRoleHierarchy(): GlobalRoleHierarchyResult",
            "+ addRoleInheritance(cmd: AddRoleInheritanceCommand): void",
            "+ removeRoleInheritance(cmd: RemoveRoleInheritanceCommand): void",
            "+ getRoleSystemGrants(roleId: long, systemCode: String): Result",
            "+ replaceRoleSystemGrants(cmd: ReplaceRoleUiGrantsCommand): Result",
        ],
        header_fill="#EFF6FF", border="#1D4ED8", is_center_focus=True,
    ))

    # 左侧：纯内存聚合根（零仓储引用！）
    b.add_class(UmlClassSpec(
        "graph", 35, 245, 415, "RoleHierarchyGraph", "«Aggregate Root»",
        attrs=[
            "- rolesById: Map<Long, DomainRoleNode>",
            "- adjacency: Map<Long, Set<Long>>",
        ],
        methods=[
            "+ failFastRejectSelfLoopOnAdd(s: long, j: long): void",
            "+ requireRole(roleId: long): DomainRoleNode",
            "+ snapshotAdjacency(): Map<Long, Set<Long>>",
            "+ addEdge(seniorId: long, juniorId: long): Set<Long>",
            "+ removeEdge(seniorId: long, juniorId: long): Set<Long>",
        ],
        header_fill="#EEF2FF", border="#4338CA",
    ))

    b.add_class(UmlClassSpec(
        "grant_agg", 35, 534, 415, "RoleSystemGrantAggregate", "«Aggregate Root»",
        attrs=[
            "- roleId: long",
            "- systemCode: String",
            "- directUiIds: Set<Long>",
        ],
        methods=[
            "+ strongEtag(): String",
            "+ replaceDirectGrants(ifMatch, uiIds): Set<Long>",
        ],
        header_fill="#EEF2FF", border="#4338CA",
    ))

    # 右侧：DDD 专属领域仓储接口 + JPA 适配器实现
    b.add_class(UmlClassSpec(
        "repo_if", 1145, 245, 420, "DddRoleHierarchyRepository", "«interface»",
        attrs=[],
        methods=[
            "+ acquireGlobalGraphLock(): void",
            "+ loadGlobalGraph(): RoleHierarchyGraph",
            "+ persistAddedEdgeAndBumpAncestors(...): void",
            "+ loadRoleSystemGrantForUpdate(roleId, sys): Agg",
            "+ saveReplacedRoleSystemGrants(agg, anc): Snap",
        ],
        header_fill="#FEF3C7", border="#D97706",
    ))

    b.add_class(UmlClassSpec(
        "repo_impl", 1145, 540, 420, "JpaDddRoleConstraintAdapter", None,
        attrs=[],
        methods=[
            "+ acquireGlobalGraphLock(): void",
            "+ loadRoleSystemGrantForUpdate(roleId, sys): Agg",
            "+ saveReplacedRoleSystemGrants(agg, anc): Snap",
        ],
        header_fill="#F1F5F9", border="#334155",
    ))

    # 下方：领域策略、操作者与审计端口
    b.add_class(UmlClassSpec(
        "ceil", 60, 745, 440, "OperatorPrivilegeCeilingPolicy", "«Domain Policy»",
        attrs=[],
        methods=["+ assertHierarchyDeltaWithinOperatorCeiling(...): void"],
        header_fill="#FEF3C7", border="#D97706",
    ))
    b.add_class(UmlClassSpec(
        "comp", 560, 745, 460, "StaticConstraintCompliancePolicy", "«Domain Policy»",
        attrs=[],
        methods=["+ assertAllEnabledSystemsCompliant(snap, adj, ...): void"],
        header_fill="#FEF3C7", border="#D97706",
    ))
    b.add_class(UmlClassSpec(
        "audit_op", 1080, 745, 465, "MutationAuditRecorder", "«interface»",
        attrs=[],
        methods=["+ recordMutation(targetId: String, summary: String, ...): void"],
        header_fill="#F8FAFC", border="#475569",
    ))

    b.add_relation("svc", "uc", "realization", ("top", 0.5), ("bottom", 0.5))
    b.add_relation("svc", "graph", "dependency", ("left", 0.30), ("right", 0.5))
    b.add_relation("svc", "grant_agg", "dependency", ("left", 0.78), ("right", 0.35), waypoints=[(490, 480), (490, 585)])
    b.add_relation("svc", "repo_if", "association", ("right", 0.35), ("left", 0.5), role_name="repository")
    b.add_relation("repo_impl", "repo_if", "realization", ("top", 0.5), ("bottom", 0.5))

    b.add_relation("svc", "ceil", "association", ("bottom", 0.18), ("top", 0.80), waypoints=[(630, 712), (412, 712)], role_name="ceilingPolicy")
    b.add_relation("svc", "comp", "association", ("bottom", 0.50), ("top", 0.50), role_name="compliancePolicy")
    b.add_relation("svc", "audit_op", "association", ("bottom", 0.82), ("top", 0.25), waypoints=[(970, 712), (1196, 712)], role_name="auditRecorder")

    b.finish("class-hierarchy-ddd")


def build_hierarchy_fullpower_class() -> None:
    b = ClassDiagramBuilder(
        "范式三（fullpower 满血模型）：角色继承与赋权协作类图（对齐课堂 7.6 满血规范）",
        "薄 FullPowerRoleHierarchyService 仅管事务转发 · 满血对象持 transient 窄协作者自主编排业务并在恢复时 reattachCollaborators",
        width=1620,
        height=930,
    )

    b.add_class(UmlClassSpec(
        "uc", 570, 75, 480, "RoleHierarchyGrantUseCase", "«interface»",
        attrs=[],
        methods=[
            "+ getGlobalRoleHierarchy(): GlobalRoleHierarchyResult",
            "+ addRoleInheritance(cmd: AddRoleInheritanceCommand): void",
            "+ removeRoleInheritance(cmd: RemoveRoleInheritanceCommand): void",
            "+ replaceRoleSystemGrants(cmd: ReplaceRoleUiGrantsCommand): Result",
        ],
        header_fill="#FEF3C7", border="#D97706",
    ))

    # 中心超薄 Service
    b.add_class(UmlClassSpec(
        "svc", 555, 305, 510, "FullPowerRoleHierarchyService", None,
        attrs=[],
        methods=[
            "+ getGlobalRoleHierarchy(): GlobalRoleHierarchyResult",
            "+ addRoleInheritance(cmd: AddRoleInheritanceCommand): void",
            "+ removeRoleInheritance(cmd: RemoveRoleInheritanceCommand): void",
            "+ replaceRoleSystemGrants(cmd: ReplaceRoleUiGrantsCommand): Result",
        ],
        header_fill="#FAF5FF", border="#7C3AED", is_center_focus=True,
    ))

    # 左侧：CatalogService 与审计端口
    b.add_class(UmlClassSpec(
        "cat", 35, 265, 435, "FullPowerRoleCatalogService", None,
        attrs=[],
        methods=[
            "+ requireCurrentOperator(): OperatorContext",
            "+ loadLockedHierarchy(actor: OperatorContext): FullPowerRoleHierarchy",
            "+ loadRoleForSystemGrantUpdate(roleId: long, sys: String): Role",
            "+ toGrantViewResult(snap): RoleSystemGrantViewResult",
        ],
        header_fill="#EFF6FF", border="#1D4ED8",
    ))

    b.add_class(UmlClassSpec(
        "audit", 35, 515, 435, "MutationAuditRecorder", "«interface»",
        attrs=[],
        methods=["+ recordMutation(targetId: String, summary: String, ...): void"],
        header_fill="#F8FAFC", border="#475569",
    ))

    # 右侧：满血领域对象
    b.add_class(UmlClassSpec(
        "fp_hier", 1145, 240, 440, "FullPowerRoleHierarchy", "«Aggregate Root»",
        attrs=[
            "- rolesById: Map<Long, RoleNode>",
            "- adjacency: Map<Long, Set<Long>>",
        ],
        methods=[
            "+ reattachCollaborators(c: FullPowerRoleCollaborators): Self",
            "+ hasCollaboratorsAttached(): boolean",
            "+ addInheritanceEdge(actor: OperatorContext, s: long, j: long): void",
            "+ removeInheritanceEdge(actor: OperatorContext, s: long, j: long): Set",
        ],
        header_fill="#FAF5FF", border="#7C3AED",
    ))

    b.add_class(UmlClassSpec(
        "fp_role", 1145, 505, 440, "FullPowerRole", "«Aggregate Root»",
        attrs=[
            "- id: long",
            "- code: String",
            "- status: RoleStatus",
            "- builtin: boolean",
        ],
        methods=[
            "+ reattachCollaborators(c: FullPowerRoleCollaborators): Self",
            "+ replaceSystemUiGrants(actor: OperatorContext, ...): Snapshot",
        ],
        header_fill="#FAF5FF", border="#7C3AED",
    ))

    # 下方：transient 窄协作者元组 + 两个专属窄端口接口
    b.add_class(UmlClassSpec(
        "collab", 565, 545, 490, "FullPowerRoleCollaborators", "«Value Object»",
        attrs=[],
        methods=[
            "+ persistencePort(): FullPowerRolePersistencePort",
            "+ complianceGateway(): FullPowerComplianceGateway",
        ],
        header_fill="#F8FAFC", border="#475569",
    ))

    b.add_class(UmlClassSpec(
        "p_port", 120, 740, 620, "FullPowerRolePersistencePort", "«interface»",
        attrs=[],
        methods=[
            "+ insertHierarchyEdgeAndBumpAncestors(s: long, j: long, ancestors: Set): void",
            "+ loadRoleDirectUiIds(sysId: long, roleId: long): Set<Long>",
            "+ saveRoleDirectGrantsWithHmacAndBumpAncestors(...): Snapshot",
        ],
        header_fill="#FEF3C7", border="#D97706",
    ))

    b.add_class(UmlClassSpec(
        "c_gw", 860, 740, 620, "FullPowerComplianceGateway", "«interface»",
        attrs=[],
        methods=[
            "+ assertRootDepartmentOperator(actor) / assertSuperAdminForBuiltinRole(actor)",
            "+ assertDeltaUiWithinCeiling(actor, sysCode, newlyAddedUiIds): void",
            "+ assertHierarchyDeltaWithinCeiling(actor, beforeAdj, afterAdj, seniorId): void",
            "+ assertAllSystemsStaticAndRolePermCompliant(afterAdj, ...): void",
        ],
        header_fill="#FEF3C7", border="#D97706",
    ))

    b.add_relation("svc", "uc", "realization", ("top", 0.5), ("bottom", 0.5))
    b.add_relation("svc", "cat", "association", ("left", 0.35), ("right", 0.45), role_name="catalog")
    b.add_relation("svc", "audit", "association", ("left", 0.78), ("right", 0.40), waypoints=[(510, 428), (510, 558)], role_name="auditRecorder")
    b.add_relation("svc", "fp_hier", "dependency", ("right", 0.35), ("left", 0.45))
    b.add_relation("svc", "fp_role", "dependency", ("right", 0.78), ("left", 0.30), waypoints=[(1105, 428), (1105, 560)])
    b.add_relation("cat", "collab", "association", ("bottom", 0.82), ("top", 0.18), waypoints=[(392, 488), (653, 488)], role_name="collaborators")

    b.add_relation("fp_hier", "collab", "association", ("bottom", 0.15), ("top", 0.82), waypoints=[(1211, 475), (966, 475)], role_name="collaborators", multiplicity="0..1")
    b.add_relation("fp_role", "collab", "association", ("left", 0.55), ("right", 0.65), role_name="collaborators", multiplicity="0..1")

    b.add_relation("collab", "p_port", "association", ("bottom", 0.25), ("top", 0.72), waypoints=[(687, 690), (566, 690)], role_name="persistencePort", multiplicity="1")
    b.add_relation("collab", "c_gw", "association", ("bottom", 0.75), ("top", 0.25), waypoints=[(932, 690), (1015, 690)], role_name="complianceGateway", multiplicity="1")

    b.finish("class-hierarchy-fullpower")


def build_hierarchy_structured_seq() -> None:
    s = SequenceDiagramBuilder(
        "范式一（structured 结构化设计）：addRoleInheritance 添加全局角色继承边顺序图",
        "统一六步标尺：①自环零I/O快检 -> ②L3加锁取数 -> ③静态判环 -> ④跨系统上界与约束检查 -> ⑤JPA落库推进闭包版本 -> ⑥同事务审计",
        width=1620,
        height=850,
    )
    s.add_lifeline("caller", 90, 130, "caller: 调用者")
    s.add_lifeline("svc", 300, 235, "service: StructuredRoleHierarchyGrantService")
    s.add_lifeline("loader", 555, 220, "loader: RbacSnapshotPersistenceLoader")
    s.add_lifeline("repos", 795, 210, "repos: Role & HierarchyJpaRepo")
    s.add_lifeline("alg", 1025, 205, ": RbacDerivationAlgorithms", is_metaclass=True)
    s.add_lifeline("pol", 1255, 215, "policies: Ceiling & Compliance")
    s.add_lifeline("audit", 1485, 200, "auditRecorder: MutationAuditRecorder")

    s.start_outer_caller_bar("caller", 145, 815)
    s.sync_call("caller", "svc", 158, 642, "addRoleInheritance(cmd)")
    s.sync_call("svc", "svc", 188, 22, "[①自环快检] assert seniorId != juniorId")
    s.sync_call("svc", "pol", 238, 26, "assertRootDepartmentOperator(actor)")
    s.sync_call("svc", "loader", 284, 26, "[②L3锁] lockAndBumpGlobalGrantVersion()")
    s.sync_call("svc", "repos", 328, 28, "senior, junior = findById & existsById(edgeKey)")
    s.sync_call("svc", "loader", 374, 26, "adj = loadGlobalAdjacency()")
    s.sync_call("svc", "alg", 420, 26, "[③判环] cycle = wouldCreateCycle(adj, seniorId, juniorId)")

    s.add_fragment("alt", "无环且全局 SSD、系统 DSD 和授权合规", "caller", "audit", 464, 790, divider_y=720, else_guard="成环或跨系统约束拒绝")
    s.sync_call("svc", "pol", 508, 24, "[④上界] assertHierarchyDeltaWithinOperatorCeiling(actor, ...)")
    s.sync_call("svc", "pol", 550, 24, "[④约束] assertAllEnabledSystemsCompliant(snapshot, candidateAdj)")
    s.sync_call("svc", "repos", 592, 20, "[⑤持久化] saveAndFlush(new RoleHierarchyEntity(s, j))")
    s.sync_call("svc", "loader", 630, 20, "[⑤闭包版本] bumpAffectedRoleClosureVersions(seniorId, candidateAdj)")
    s.sync_call("svc", "audit", 668, 20, "[⑥审计] recordMutation(edgeId, summary, before, after)")
    s.reply("svc", "caller", 764, "throw 409 (ROLE_CYCLE / CONSTRAINT)", is_exception=True)

    s.finish("seq-hierarchy-structured")


def build_hierarchy_ddd_seq() -> None:
    s = SequenceDiagramBuilder(
        "范式二（ddd 领域驱动设计）：addRoleInheritance 添加全局角色继承边顺序图",
        "统一六步标尺：①RoleHierarchyGraph自环快检 -> ②仓储加锁装载纯聚合 -> ③graph.addEdge判环 -> ④跨聚合约束 -> ⑤仓储保存 -> ⑥审计",
        width=1620,
        height=850,
    )
    s.add_lifeline("caller", 90, 130, "caller: 调用者")
    s.add_lifeline("app", 295, 220, "service: DddRoleHierarchyService")
    s.add_lifeline("gmeta", 525, 195, ": RoleHierarchyGraph", is_metaclass=True)
    s.add_lifeline("repo", 755, 220, "repository: DddRoleHierarchyRepository")
    s.add_lifeline("graph", 995, 215, "graph: RoleHierarchyGraph")
    s.add_lifeline("pol", 1235, 215, "policies: Ceiling & Compliance")
    s.add_lifeline("audit", 1475, 200, "auditRecorder: MutationAuditRecorder")

    s.start_outer_caller_bar("caller", 145, 815)
    s.sync_call("caller", "app", 158, 642, "addRoleInheritance(cmd)")
    s.sync_call("app", "gmeta", 196, 26, "[①自环快检] failFastRejectSelfLoopOnAdd(seniorId, juniorId)")
    s.sync_call("app", "repo", 242, 26, "[②L3锁] acquireGlobalGraphLock()")
    s.sync_call("app", "repo", 288, 28, "[②装载纯聚合] graph = loadGlobalGraph()")
    s.sync_call("app", "graph", 336, 26, "senior, junior = requireRole(id)")
    s.sync_call("app", "graph", 382, 36, "[③聚合内判环] affectedAncestors = addEdge(s, j)", bar_fill="#E0E7FF")

    s.add_fragment("alt", "无环且上界、全局 SSD、系统 DSD 和授权合规", "caller", "audit", 436, 790, divider_y=718, else_guard="聚合抛成环或策略抛约束违规")
    s.sync_call("app", "pol", 482, 28, "[④上界] assertHierarchyDeltaWithinOperatorCeiling(actor, ...)")
    s.sync_call("app", "pol", 530, 28, "[④约束] assertAllEnabledSystemsCompliant(snapshot, afterAdj)")
    s.sync_call("app", "repo", 580, 28, "[⑤持久化] persistAddedEdgeAndBumpAncestors(s, j, affectedAncestors)")
    s.sync_call("app", "audit", 630, 26, "[⑥审计] recordMutation(edgeId, '[DDD] 添加全局继承边', ...)")
    s.reply("app", "caller", 688, "void (同事务写 sys_audit_log)")
    s.reply("app", "caller", 764, "throw 409 (ROLE_CYCLE / CONSTRAINT)", is_exception=True)

    s.finish("seq-hierarchy-ddd")


def build_hierarchy_fullpower_seq() -> None:
    s = SequenceDiagramBuilder(
        "范式三（fullpower 满血模型）：addRoleInheritance 添加全局角色继承边顺序图",
        "统一六步标尺：①自环快检 -> ②Catalog加载并reattach窄协作者 -> ③满血对象内判环 -> ④窄网关约束 -> ⑤窄端口落库 -> ⑥审计",
        width=1640,
        height=860,
    )
    s.add_lifeline("caller", 90, 130, "caller: 调用者")
    s.add_lifeline("svc", 300, 225, "service: FullPowerRoleHierarchyService")
    s.add_lifeline("cat", 545, 220, "catalog: FullPowerRoleCatalogService")
    s.add_lifeline("domain", 805, 235, "hierarchy: FullPowerRoleHierarchy")
    s.add_lifeline("gw", 1070, 225, "gateway: FullPowerComplianceGateway")
    s.add_lifeline("port", 1315, 215, "port: FullPowerRolePersistencePort")
    s.add_lifeline("audit", 1528, 168, "audit: AuditRecorder")

    s.start_outer_caller_bar("caller", 145, 825)
    s.sync_call("caller", "svc", 158, 650, "addRoleInheritance(cmd)")
    s.sync_call("svc", "svc", 186, 20, "[①自环快检] assert seniorId != juniorId")
    s.sync_call("svc", "cat", 230, 24, "actor = requireCurrentOperator()")
    s.sync_call("svc", "cat", 272, 78, "[②加载并挂载窄端口] hierarchy = loadLockedHierarchy(actor)")
    s.sync_call("cat", "port", 294, 22, "rawGraph = lockAndLoadGlobalHierarchy()")
    s.sync_call("cat", "domain", 324, 20, "reattachCollaborators(collaborators)", bar_fill="#F3E8FF")

    s.add_fragment("alt", "无环且窄协作者通过全局 SSD、系统 DSD 和授权检查", "caller", "audit", 368, 798, divider_y=728, else_guard="成环或跨系统约束拒绝")
    s.sync_call("svc", "domain", 412, 236, "addInheritanceEdge(actor, seniorId, juniorId)", bar_fill="#F3E8FF")
    s.sync_call("domain", "gw", 442, 24, "assertRootDepartmentOperator / assertSuperAdminForBuiltinRole")
    s.sync_call("domain", "domain", 478, 22, "[③满血内聚判环] assertEdgeAbsentAndAcyclic(s, j)")
    s.sync_call("domain", "gw", 524, 24, "[④上界] assertHierarchyDeltaWithinCeiling(actor, before, after)")
    s.sync_call("domain", "gw", 564, 24, "[④约束] assertAllSystemsStaticAndRolePermCompliant(afterAdj)")
    s.sync_call("domain", "port", 604, 22, "[⑤持久化委派] insertHierarchyEdgeAndBumpAncestors(s, j, ancestors)")
    s.sync_call("svc", "audit", 666, 24, "[⑥审计] recordMutation(edgeId, '[FullPower] 添加全局继承边', ...)")
    s.reply("svc", "caller", 708, "void (推进祖先 closure_version)")
    s.reply("svc", "caller", 772, "throw 409 (ROLE_CYCLE / CONSTRAINT)", is_exception=True)

    s.finish("seq-hierarchy-fullpower")


def build_grant_structured_seq() -> None:
    s = SequenceDiagramBuilder(
        "范式一（structured 结构化设计）：replaceRoleSystemGrants 替换系统 UI 授权顺序图 (ROLE-02)",
        "特征：Service 入口先快检空白 If-Match (未申锁直接抛 412) -> 条件 L3->L2 锁 -> computeStrongVersionTag 比对 -> 目录禁选与合规 -> HMAC 落库",
        width=1660,
        height=880,
    )
    s.add_lifeline("caller", 88, 125, "caller: 调用者")
    s.add_lifeline("svc", 295, 230, "service: StructuredRoleHierarchyGrantService")
    s.add_lifeline("loader", 545, 215, "loader: RbacSnapshotPersistenceLoader")
    s.add_lifeline("hmac", 785, 215, "hmac: HmacIntegrity & RoleUiRepo")
    s.add_lifeline("calc", 1025, 215, ": RoleGrantVersionTagCalculator", is_metaclass=True)
    s.add_lifeline("pol", 1265, 215, "policies: Ceiling & Compliance")
    s.add_lifeline("audit", 1505, 195, "auditRecorder: MutationAuditRecorder")

    s.start_outer_caller_bar("caller", 145, 845)
    s.sync_call("caller", "svc", 158, 672, "replaceRoleSystemGrants(cmd)")
    s.sync_call("svc", "svc", 186, 22, "[①前置快检] assert nonBlank(ifMatchEtag) (缺失未加锁即抛 412)")
    s.sync_call("svc", "pol", 232, 24, "assertRootDepartmentOperator(actor)")
    s.sync_call("svc", "loader", 274, 26, "[②条件 L3->L2 锁] lockForRoleSystemGrants(sys, roleId) + findByIdForUpdate")
    s.sync_call("svc", "hmac", 318, 26, "directGrants = loadVerifiedDirectGrantsBySystem(systemId)")
    s.sync_call("svc", "calc", 362, 26, "[③算强标签] currentEtag = computeStrongVersionTag(sysCode, roleId, currentDirect)")

    s.add_fragment("alt", "currentEtag == ifMatch 且无 DIRECTORY/核心移除，上界与权限约束合规", "caller", "audit", 408, 820, divider_y=748, else_guard="过期 ETag(412) / 目录禁选(400) / 权限约束冲突(409)")
    s.sync_call("svc", "loader", 452, 24, "[④节点校验] uiNodes = loadSystemUiNodes(sysId) (拦截 DIRECTORY & 核心自举)")
    s.sync_call("svc", "pol", 494, 24, "[⑤上界与约束] assertDeltaUiWithinOperatorCeiling + assertAllEnabledSystemsCompliant")
    s.sync_call("svc", "hmac", 536, 24, "[⑥签名落库] deleteBySystemIdAndRoleId + save(buildSignedRoleUiGrant(...))")
    s.sync_call("svc", "loader", 578, 24, "[⑥闭包推进] bumped = bumpAffectedRoleClosureVersions([roleId], adj)")
    s.sync_call("svc", "audit", 620, 24, "[⑦同事务审计] recordMutation(role@sys, '更新角色直接 UI 授权', before, after)")
    s.sync_call("svc", "loader", 662, 24, "view = assembleRoleSystemGrantView(role, system)")
    s.reply("svc", "caller", 718, "RoleSystemGrantViewResult (新 ETag)")
    s.reply("svc", "caller", 792, "throw 412 / 400 / 409 (事务回滚)", is_exception=True)

    s.finish("seq-grant-structured")


def build_grant_ddd_seq() -> None:
    s = SequenceDiagramBuilder(
        "范式二（ddd 领域驱动设计）：replaceRoleSystemGrants 替换系统 UI 授权顺序图 (ROLE-02)",
        "特征：仓储先加锁装载聚合 loadRoleSystemGrantForUpdate -> 聚合 replaceDirectGrants 内聚校验空白/过期 If-Match 与目录禁选 -> 跨聚合策略 -> 保存",
        width=1660,
        height=880,
    )
    s.add_lifeline("caller", 88, 125, "caller: 调用者")
    s.add_lifeline("app", 295, 220, "service: DddRoleHierarchyService")
    s.add_lifeline("repo", 545, 230, "repository: DddRoleHierarchyRepository")
    s.add_lifeline("agg", 805, 235, "aggregate: RoleSystemGrantAggregate")
    s.add_lifeline("calc", 1050, 200, ": RoleGrantVersionTagCalculator", is_metaclass=True)
    s.add_lifeline("pol", 1275, 210, "policies: Ceiling & Compliance")
    s.add_lifeline("audit", 1505, 195, "auditRecorder: MutationAuditRecorder")

    s.start_outer_caller_bar("caller", 145, 845)
    s.sync_call("caller", "app", 158, 672, "replaceRoleSystemGrants(cmd)")
    s.sync_call("app", "repo", 192, 30, "[①加锁装载聚合] aggregate = loadRoleSystemGrantForUpdate(roleId, sysCode)")
    s.sync_call("app", "pol", 240, 26, "assertSuperAdminForBuiltinRole(actor) / assertRootDepartmentOperator(actor)")

    s.add_fragment("alt", "聚合 replaceDirectGrants 校验 If-Match 非空匹配、无目录/核心违规且跨聚合约束合规", "caller", "audit", 284, 820, divider_y=748, else_guard="缺少或过期 If-Match(412) / 目录禁选(400) / 权限约束冲突(409)")
    s.sync_call("app", "agg", 330, 88, "[②聚合不变量] newlyAdded = replaceDirectGrants(ifMatchEtag, uiIds)", bar_fill="#E0E7FF")
    s.sync_call("agg", "calc", 358, 24, "expectedEtag = computeStrongVersionTag(sysCode, roleId, directUiIds)")
    s.sync_call("agg", "agg", 390, 18, "校验 nonBlank & ETag 一致 & 禁选 DIRECTORY & 核心保护")
    s.sync_call("app", "pol", 442, 26, "[③上界校验] assertDeltaUiWithinOperatorCeiling(actor, sysCode, newlyAdded)")
    s.sync_call("app", "repo", 486, 26, "graph = loadGlobalGraph() + loadGlobalStaticComplianceSnapshot()")
    s.sync_call("app", "pol", 530, 26, "[④跨聚合约束] assertAllEnabledSystemsCompliant(snap, graph.snapshotAdjacency(), ...)")
    s.sync_call("app", "repo", 576, 28, "[⑤签名落库] saved = saveReplacedRoleSystemGrants(aggregate, affectedAncestors)")
    s.sync_call("app", "audit", 624, 26, "[⑥同事务审计] recordMutation(role@sys, '[DDD] 替换角色直接 UI 授权', ...)")
    s.reply("app", "caller", 712, "toGrantViewResult(saved) (新 ETag)")
    s.reply("app", "caller", 792, "throw 412 / 400 / 409 (回滚释放锁)", is_exception=True)

    s.finish("seq-grant-ddd")


def build_grant_fullpower_seq() -> None:
    s = SequenceDiagramBuilder(
        "范式三（fullpower 满血模型）：replaceRoleSystemGrants 替换系统 UI 授权顺序图 (ROLE-02)",
        "特征：Catalog 按条件 L3->L2 锁装载 FullPowerRole 并 reattach 窄协作者 -> 满血角色 replaceSystemUiGrants 自主校验 If-Match、窄网关合规与窄端口落库",
        width=1680,
        height=890,
    )
    s.add_lifeline("caller", 88, 125, "caller: 调用者")
    s.add_lifeline("svc", 295, 220, "service: FullPowerRoleHierarchyService")
    s.add_lifeline("cat", 540, 225, "catalog: FullPowerRoleCatalogService")
    s.add_lifeline("role", 795, 220, "role: FullPowerRole")
    s.add_lifeline("gw", 1045, 220, "gateway: FullPowerComplianceGateway")
    s.add_lifeline("port", 1295, 220, "port: FullPowerRolePersistencePort")
    s.add_lifeline("audit", 1535, 180, "audit: AuditRecorder")

    s.start_outer_caller_bar("caller", 145, 855)
    s.sync_call("caller", "svc", 158, 682, "replaceRoleSystemGrants(cmd)")
    s.sync_call("svc", "cat", 188, 24, "actor = requireCurrentOperator()")
    s.sync_call("svc", "cat", 228, 64, "[①加锁装载并挂载窄端口] role = loadRoleForSystemGrantUpdate(roleId, sysCode)")
    s.sync_call("cat", "role", 258, 22, "reattachCollaborators(collaborators)", bar_fill="#F3E8FF")

    s.add_fragment("alt", "满血对象校验 If-Match 非空且匹配、无目录/核心违规，且窄网关合规通过", "caller", "audit", 310, 830, divider_y=758, else_guard="缺少或过期 If-Match(412) / 目录禁选(400) / 权限约束冲突(409)")
    s.sync_call("svc", "role", 354, 258, "snap = replaceSystemUiGrants(actor, sysCode, ifMatchEtag, uiIds)", bar_fill="#F3E8FF")
    s.sync_call("role", "role", 376, 18, "[②首行快检] assert nonBlank(ifMatchEtag) (缺失抛 412)")
    s.sync_call("role", "gw", 412, 22, "assertSuperAdminForBuiltinRole / assertRootDepartmentOperator")
    s.sync_call("role", "port", 450, 24, "[③比对 ETag & UI 树] loadRoleDirectUiIds + computeStrongVersionTag + loadSystemUiTree")
    s.sync_call("role", "gw", 492, 24, "[④窄网关合规] assertDeltaUiWithinCeiling + assertAllSystemsStaticAndRolePermCompliant")
    s.sync_call("role", "port", 536, 26, "[⑤窄端口落库] saveRoleDirectGrantsWithHmacAndBumpAncestors(sysId, id, uiIds, ancestors)")
    s.sync_call("svc", "cat", 632, 24, "res = toGrantViewResult(snap)")
    s.sync_call("svc", "audit", 674, 24, "[⑥同事务审计] recordMutation(role@sys, '[FullPower] 满血角色自主更新直接 UI 授权', ...)")
    s.reply("svc", "caller", 724, "RoleSystemGrantViewResult (新 ETag)")
    s.reply("svc", "caller", 802, "throw 412 / 400 / 409 (回滚释放锁)", is_exception=True)

    s.finish("seq-grant-fullpower")


def build_reactive_fullpower_class() -> None:
    b = ClassDiagramBuilder(
        "FullPower 专属函数式响应式（Spring WebFlux + Spring Data R2DBC）高频读平面协作类图",
        "以 FullPowerReactiveQueryService 为中心 · 物理隔离阻塞 DataSource/JPA · 认证期满血 FullPowerUserSession 同请求零二次回源复用",
        width=1740,
        height=900,
    )

    b.add_class(UmlClassSpec(
        "router", 35, 88, 430, "FullPowerReactiveRouterConfig", None,
        attrs=[],
        methods=[
            "+ fullPowerReactiveQueryHandler(...): Handler",
            "+ fullPowerHighFrequencyReadRouter(h): RouterFunction",
        ],
        header_fill="#FEF3C7", border="#D97706",
    ))

    b.add_class(UmlClassSpec(
        "handler", 555, 82, 530, "FullPowerReactiveQueryHandler", None,
        attrs=[],
        methods=[
            "+ handleCurrentIdentity(req: ServerRequest): Mono<ServerResponse>",
            "+ handleCheckApiPermission(req: ServerRequest): Mono<ServerResponse>",
            "+ handleListDepartments(req: ServerRequest): Mono<ServerResponse>",
            "+ handleEvaluateAuthorization(req: ServerRequest): Mono<ServerResponse>",
        ],
        header_fill="#FEF3C7", border="#D97706",
    ))

    b.add_class(UmlClassSpec(
        "uc", 1265, 88, 435, "ReactiveHighFrequencyQueryUseCase", "«interface»",
        attrs=[],
        methods=[
            "+ getCurrentIdentityReactive(): Mono<CurrentIdentityResult>",
            "+ checkCurrentApiPermissionReactive(opId): Mono<Result>",
            "+ listEnabledDepartmentsReactive(q): Mono<PageResult>",
        ],
        header_fill="#FEF3C7", border="#D97706",
    ))

    # 中心响应式 Service
    b.add_class(UmlClassSpec(
        "svc", 545, 340, 550, "FullPowerReactiveQueryService", None,
        attrs=[],
        methods=[
            "+ getCurrentIdentityReactive(): Mono<CurrentIdentityResult>",
            "+ listCurrentApiPermissionsReactive(): Mono<ApiPermissionListResult>",
            "+ checkCurrentApiPermissionReactive(opId: String): Mono<Result>",
            "+ listEnabledDepartmentsReactive(q: DepartmentDirectoryQuery): Mono",
            "+ evaluatePermissionReactive(cmd: SimulationCommand): Mono",
            "- loadCurrentSessionReactive(): Mono<FullPowerUserSession>",
        ],
        header_fill="#FAF5FF", border="#7C3AED", is_center_focus=True,
    ))

    b.add_class(UmlClassSpec(
        "fp_sess", 35, 320, 415, "FullPowerUserSession", "«Aggregate Root»",
        attrs=[
            "- sessionId: long",
            "- systemCode: String",
            "- conflict: boolean",
            "- effectiveRoleCodes: List<String>",
        ],
        methods=[
            "+ isApiOperationAllowed(opId: String): boolean",
            "+ isUiPermissionAllowed(code: String): boolean",
            "+ mergedEffectivePermissions(): List<String>",
        ],
        header_fill="#FAF5FF", border="#7C3AED",
    ))

    b.add_class(UmlClassSpec(
        "sim_pol", 35, 585, 415, "AuthorizationSimulationPolicy", "«Domain Policy»",
        attrs=[],
        methods=[
            "+ evaluate(raw, target): AuthorizationEvaluationResult",
        ],
        header_fill="#EEF2FF", border="#4338CA",
    ))

    b.add_class(UmlClassSpec(
        "sess_port", 1270, 345, 430, "FullPowerReactiveSessionPort", "«interface»",
        attrs=[],
        methods=[
            "+ currentAuthenticatedSessionReactive(): Mono<Session>",
            "+ requireCurrentOperatorReactive(): Mono<OperatorContext>",
            "+ loadFullPowerSessionReactive(sid, sys): Mono<Session>",
        ],
        header_fill="#F8FAFC", border="#475569",
    ))

    b.add_class(UmlClassSpec(
        "resolver", 1270, 535, 430, "ReactiveSessionAuthzResolver", None,
        attrs=[],
        methods=[
            "+ authenticateReactive(jti, sub, sid, aud, tv): Mono",
            "+ currentAuthenticatedSessionReactive(): Mono<Session>",
        ],
        header_fill="#EFF6FF", border="#1D4ED8",
    ))

    b.add_class(UmlClassSpec(
        "read_port", 510, 730, 530, "FullPowerReactiveReadPort", "«interface»",
        attrs=[],
        methods=[
            "+ loadSessionHeaderReactive(sid: long, sys: String): Mono<Header>",
            "+ loadAuthoritativeSessionInputsReactive(h): Mono<Inputs>",
            "+ queryEnabledDepartmentsReactive(q): Mono<DepartmentPageResult>",
        ],
        header_fill="#FEF3C7", border="#D97706",
    ))

    b.add_class(UmlClassSpec(
        "r2dbc_adp", 1185, 730, 515, "R2dbcFullPowerSnapshotAndDirectoryAdapter", None,
        attrs=[],
        methods=[
            "+ loadAuthoritativeSessionInputsReactive(h): Mono<Inputs>",
            "+ queryEnabledDepartmentsReactive(q): Mono<DepartmentPageResult>",
        ],
        header_fill="#F1F5F9", border="#334155",
    ))

    b.add_relation("router", "handler", "dependency", ("right", 0.5), ("left", 0.45))
    b.add_relation("handler", "uc", "association", ("right", 0.52), ("left", 0.50), role_name="reactiveQueryUseCase")
    b.add_relation("svc", "uc", "realization", ("top", 0.85), ("bottom", 0.25), waypoints=[(1012, 285), (1373, 285)])
    b.add_relation("svc", "fp_sess", "dependency", ("left", 0.35), ("right", 0.45))
    b.add_relation("svc", "sim_pol", "association", ("left", 0.82), ("right", 0.45), waypoints=[(500, 510), (500, 625)], role_name="simulationPolicy")
    b.add_relation("svc", "sess_port", "association", ("right", 0.25), ("left", 0.50), role_name="reactiveSessionPort")
    b.add_relation("resolver", "sess_port", "realization", ("top", 0.5), ("bottom", 0.5))
    b.add_relation("svc", "read_port", "association", ("bottom", 0.40), ("top", 0.48), role_name="reactiveReadPort")
    b.add_relation("resolver", "read_port", "association", ("left", 0.65), ("top", 0.88), waypoints=[(976, 608)], role_name="reactiveReadPort")
    b.add_relation("r2dbc_adp", "read_port", "realization", ("left", 0.5), ("right", 0.5))

    b.finish("class-reactive-fullpower")


def build_reactive_vs_mvc_seq() -> None:
    s = SequenceDiagramBuilder(
        "FullPower 高频 API 权限校验（GET /auth/api-permissions/{operationId}）非阻塞响应式顺序图",
        "对比 MVC 同步线程模型：WebFlux EventLoop 全程 Mono/Flux 组合 · 认证期会话同请求零二次 I/O 复用 · 原样回显 operationId",
        width=1680,
        height=840,
    )
    s.add_lifeline("caller", 88, 125, "caller: 调用者")
    s.add_lifeline("sec", 285, 215, "filter: ReactiveSecurityWebFilter")
    s.add_lifeline("res", 530, 215, "resolver: ReactiveSessionAuthzResolver")
    s.add_lifeline("cache", 765, 200, "cache: ScopedAuthzSnapshotCache")
    s.add_lifeline("r2dbc", 1000, 215, "r2dbc: R2dbcFullPowerAdapter")
    s.add_lifeline("hdl", 1250, 215, "handler: FullPowerReactiveQueryHandler")
    s.add_lifeline("svc", 1510, 230, "service: FullPowerReactiveQueryService")

    s.start_outer_caller_bar("caller", 145, 780)
    s.sync_call("caller", "sec", 160, 595, "GET /auth/api-permissions/CV (Bearer JWT)")
    s.sync_call("sec", "res", 200, 325, "authenticateReactive(jti, sub, sid, 'course-project-management', tv)")
    s.sync_call("res", "r2dbc", 238, 28, "verifiedUser = verifyRevocationAndLoadUserReactive(jti, sub, tv)")
    s.sync_call("res", "r2dbc", 284, 28, "header = loadSessionHeaderForVerifiedUserReactive(...)")
    s.sync_call("res", "cache", 330, 28, "optSnap = getReactive('rbac:authz:v2:cpm:sid:...:rcDigest')")

    s.add_fragment("opt", "optSnap.isEmpty() (缓存未命中回源 R2DBC 并逐行验签三表 HMAC)", "res", "r2dbc", 372, 505)
    s.sync_call("res", "r2dbc", 418, 30, "rawInputs = loadAuthoritativeSessionInputsReactive(header)")
    s.sync_call("res", "cache", 462, 28, "putReactive(scopedKey, derivedSnapshot)")

    s.sync_call("sec", "hdl", 558, 155, "handleCheckApiPermission(request) [Context 携带 FullPowerUserSession]")
    s.sync_call("hdl", "svc", 594, 82, "checkCurrentApiPermissionReactive('CV')", bar_fill="#F3E8FF")
    s.sync_call("svc", "res", 620, 28, "currentAuthenticatedSessionReactive() -> Mono.map(isApiOperationAllowed)")
    s.reply("hdl", "sec", 698, "200 OK {'operationId':'CV', 'allowed':true} + X-RBAC3-Plane")
    s.reply("sec", "caller", 740, "HTTP 200 JSON (ReactiveMongoTemplate 异步写日志)")

    s.finish("seq-reactive-vs-mvc")


def build_course_integration_seq() -> None:
    s = SequenceDiagramBuilder(
        "课程项目管理系统（course-project-management）与 RBAC3 权限中心集成鉴权及幂等审计顺序图",
        "覆盖同源网关前置操作守门（CourseIntegrationProxyFilter）、外部身份权限回显与 POST /auth/audit-logs requestId 幂等落库",
        width=1720,
        height=850,
    )
    s.add_lifeline("caller", 90, 130, "caller: 调用者")
    s.add_lifeline("proxy", 300, 225, "proxy: CourseIntegrationProxyFilter")
    s.add_lifeline("snap", 545, 215, "snapPort: ScopedSessionAuthzResolver")
    s.add_lifeline("cpm", 790, 220, "courseBe: course-project-mgt")
    s.add_lifeline("ext", 1040, 230, "authApi: ExternalAuthAndDirectoryController")
    s.add_lifeline("audit", 1295, 230, "auditPort: TransactionalAuditPersistence")
    s.add_lifeline("store", 1585, 190, "stores: MySQL & Mongo")

    s.start_outer_caller_bar("caller", 145, 795)
    s.sync_call("caller", "ext", 160, 40, "token = POST /auth/login {username, systems:['course-project-management']}")
    s.sync_call("caller", "proxy", 230, 540, "POST /api/courses (Bearer JWT, 附伪造 X-Audit-Service-Key)")
    s.sync_call("proxy", "snap", 268, 36, "snapshot = loadOrComputeSessionSnapshot(sid, 'course-project-management')")

    s.add_fragment("alt", "snapshot.effectiveApiOperationIds().contains('createCourse')", "caller", "store", 320, 755, divider_y=676, else_guard="缺少该课程操作权限")
    s.sync_call("proxy", "cpm", 366, 282, "转发 POST /courses (剥离客户端伪造 X-Audit-Service-Key)")
    s.sync_call("cpm", "ext", 404, 34, "GET /auth/api-permissions/createCourse -> {'operationId':'createCourse','allowed':true}")
    s.sync_call("cpm", "ext", 458, 156, "POST /auth/audit-logs {requestId, type:'course_created', after:{courseId:...}}")
    s.sync_call("ext", "audit", 490, 112, "writeExternalAuditIdempotent(cmd, authHeader, serviceKey)")
    s.sync_call("audit", "store", 520, 22, "查重 requestId + AES 加密姓名 + 写 sys_audit_log")
    s.sync_call("audit", "store", 568, 22, "afterCommit 投影 MongoDB rbac_audit_log_views")
    s.reply("cpm", "proxy", 632, "201 Created + X-Audit-State: confirmed")
    s.reply("proxy", "caller", 730, "403 {'code':'FORBIDDEN', 'message':'缺少课程操作权限'}", is_exception=True)

    s.finish("seq-course-integration-audit")


def build_state_machines() -> None:
    c = DualCanvas(1620, 880, bg="#FFFFFF")
    c.rect(0, 0, 1620, 68, fill="#F8FAFC", stroke="none", stroke_width=0, layer="under")
    c.line(0, 68, 1620, 68, stroke="#CBD5E1", stroke_width=1.5, layer="under")
    c.text(30, 14, "RBAC3 核心领域对象生命周期状态机图（100% 锚定真实代码状态枚举与持久化字段）", size=20, style="bold")
    c.text(30, 42, "严格遵循 UML 2.5 状态机规范：初始边无事件/守卫 · 守卫条件不重复源状态 · 可逆启停不虚构伪终态", size=12, fill="#334155")

    # 右上角 UML 状态机图例
    c.rect(1168, 10, 424, 48, fill="#FFFFFF", stroke="#94A3B8", stroke_width=1.4, rx=6)
    c.text(1180, 18, "图例：", size=11, style="bold", fill="#0F172A")
    c.circle(1232, 25, 6, fill="#0F172A", stroke="#0F172A")
    c.text(1244, 17, "初始态", size=11, style="bold", fill="#0F172A")
    c.circle(1306, 25, 8, fill="#FFFFFF", stroke="#0F172A", stroke_width=1.7)
    c.circle(1306, 25, 4, fill="#0F172A", stroke="#0F172A")
    c.text(1320, 17, "生命周期终态", size=11, style="bold", fill="#0F172A")
    c.rect(1414, 18, 18, 13, fill="#ECFDF5", stroke="#059669", stroke_width=1.6, rx=3)
    c.text(1438, 17, "活动/启用态", size=11, style="bold", fill="#065F46")
    c.text(1224, 37, "迁移标签格式：event [guardCondition] / atomicEffect", size=11, style="bold", fill="#334155")

    def draw_init(cx: float, cy: float) -> None:
        c.circle(cx, cy, 9, fill="#0F172A", stroke="#0F172A")

    def draw_final(cx: float, cy: float) -> None:
        c.circle(cx, cy, 12, fill="#FFFFFF", stroke="#0F172A", stroke_width=2.0)
        c.circle(cx, cy, 6.5, fill="#0F172A", stroke="#0F172A")

    def draw_state(x: float, y: float, w: float, h: float, name: str, note: str, fill: str = "#EFF6FF", stroke: str = "#1D4ED8") -> BoxRect:
        c.rect(x + 2, y + 2, w, h, fill="#E2E8F0", stroke="none", stroke_width=0, rx=10)
        c.rect(x, y, w, h, fill=fill, stroke=stroke, stroke_width=2.0, rx=10)
        c.line(x, y + 30, x + w, y + 30, stroke=stroke, stroke_width=1.4)
        c.text(x + w / 2, y + 6, name, size=14, style="bold", fill="#0F172A", anchor="middle")
        c.text(x + w / 2, y + 36, note, size=12, style="bold", fill="#1E293B", anchor="middle")
        return BoxRect(name, x, y, w, h)

    # Panel 1: AccountStatus (ACTIVE, DISABLED, SUSPENDED, DELETED)
    c.rect(30, 78, 765, 375, fill="#F8FAFC", stroke="#94A3B8", stroke_width=1.6, rx=8)
    c.text(48, 89, "1. 用户账号生命周期 — AccountStatus (ACTIVE / DISABLED / SUSPENDED / DELETED)", size=14, style="bold")

    draw_init(66, 188)
    st_act = draw_state(112, 158, 195, 64, "ACTIVE", "正常认证；含 lockedUntil", "#ECFDF5", "#059669")
    st_dis = draw_state(565, 158, 195, 64, "DISABLED", "禁登，历史令牌即刻拒止", "#FEF3C7", "#D97706")
    st_sus = draw_state(112, 345, 195, 64, "SUSPENDED", "安全挂起态，禁止访问", "#FEF3C7", "#D97706")
    st_del = draw_state(565, 345, 195, 64, "DELETED", "逻辑删除终态 (清直接角色)", "#FEF2F2", "#DC2626")

    c.line(75, 188, st_act.x, 188, stroke="#0F172A", stroke_width=1.9)
    c.arrow_open(75, 188, st_act.x, 188, color="#0F172A")

    c.polyline([(165, 158), (165, 130), (255, 130), (255, 158)], stroke="#1E293B", stroke_width=1.7)
    c.arrow_open(255, 130, 255, 158, color="#1E293B")
    c.text(210, 110, "recordFailedLogin [failedCount=5] / lock15m", size=11, style="bold", anchor="middle", bg_halo="#F8FAFC")

    c.line(st_act.x2, 173, st_dis.x, 173, stroke="#1E293B", stroke_width=1.8)
    c.arrow_open(st_act.x2, 173, st_dis.x, 173, color="#1E293B")
    c.text(436, 151, "disableUser [preservesSuperAdmin]", size=11, style="bold", anchor="middle", bg_halo="#F8FAFC")

    c.line(st_dis.x, 204, st_act.x2, 204, stroke="#1E293B", stroke_width=1.8)
    c.arrow_open(st_dis.x, 204, st_act.x2, 204, color="#1E293B")
    c.text(436, 211, "enableUser [staticConstraintsCompliant]", size=11, style="bold", anchor="middle", bg_halo="#F8FAFC")

    c.line(185, st_act.y2, 185, st_sus.y, stroke="#1E293B", stroke_width=1.8)
    c.arrow_open(185, st_act.y2, 185, st_sus.y, color="#1E293B")
    c.text(176, 275, "suspendAccount", size=11, style="bold", anchor="end", bg_halo="#F8FAFC")

    c.line(238, st_sus.y, 238, st_act.y2, stroke="#1E293B", stroke_width=1.8)
    c.arrow_open(238, st_sus.y, 238, st_act.y2, color="#1E293B")
    c.text(247, 275, "resumeAccount", size=11, style="bold", anchor="start", bg_halo="#F8FAFC")

    c.line(st_act.x2, 214, st_del.x, 355, stroke="#B91C1C", stroke_width=1.8)
    c.arrow_open(st_act.x2, 214, st_del.x, 355, color="#B91C1C")
    c.text(436, 294, "deleteUser [preservesSuperAdmin]", size=11, style="bold", fill="#991B1B", anchor="middle", bg_halo="#F8FAFC")

    c.line(662, st_dis.y2, 662, st_del.y, stroke="#B91C1C", stroke_width=1.8)
    c.arrow_open(662, st_dis.y2, 662, st_del.y, color="#B91C1C")
    c.text(672, 278, "deleteUser", size=11, style="bold", fill="#991B1B", anchor="start", bg_halo="#F8FAFC")

    # Panel 2: SessionStatus (ACTIVE, REVOKED)
    c.rect(825, 78, 765, 375, fill="#F8FAFC", stroke="#94A3B8", stroke_width=1.6, rx=8)
    c.text(843, 89, "2. 目标系统会话生命周期 — SessionStatus (ACTIVE / REVOKED)", size=14, style="bold")

    draw_init(862, 225)
    st_s_act = draw_state(912, 192, 215, 66, "ACTIVE", "派生 conflict；校验 expiresAt", "#ECFDF5", "#059669")
    st_s_rev = draw_state(1355, 192, 205, 66, "REVOKED", "会话终止终态 (jti 进撤销表)", "#FEF2F2", "#DC2626")

    c.line(871, 225, st_s_act.x, 225, stroke="#0F172A", stroke_width=1.9)
    c.arrow_open(871, 225, st_s_act.x, 225, color="#0F172A")

    c.polyline([(965, 192), (965, 146), (1075, 146), (1075, 192)], stroke="#059669", stroke_width=1.8)
    c.arrow_open(1075, 146, 1075, 192, color="#059669")
    c.text(1055, 123, "replaceSessionActiveRoles [validDirectSubset] / bumpSessionVersion", size=11, style="bold", fill="#065F46", anchor="middle", bg_halo="#F8FAFC")

    c.line(st_s_act.x2, 225, st_s_rev.x, 225, stroke="#B91C1C", stroke_width=1.8)
    c.arrow_open(st_s_act.x2, 225, st_s_rev.x, 225, color="#B91C1C")
    c.text(1241, 202, "logout / recordTokenRevocation", size=11, style="bold", fill="#991B1B", anchor="middle", bg_halo="#F8FAFC")

    c.polyline([(1020, st_s_act.y2), (1020, 330), (1435, 330), (1435, st_s_rev.y2)], stroke="#B91C1C", stroke_width=1.8)
    c.arrow_open(1435, 330, 1435, st_s_rev.y2, color="#B91C1C")
    c.text(1228, 339, "changeMyPassword [oldPasswordMatched] / bumpUserTokenVersion", size=11, style="bold", fill="#991B1B", anchor="middle", bg_halo="#F8FAFC")

    c.polyline([(955, st_s_act.y2), (955, 388), (1495, 388), (1495, st_s_rev.y2)], stroke="#B91C1C", stroke_width=1.8)
    c.arrow_open(1495, 388, 1495, st_s_rev.y2, color="#B91C1C")
    c.text(1225, 397, "moveUserDepartment / clearDirectRolesAndRevokeAll", size=11, style="bold", fill="#991B1B", anchor="middle", bg_halo="#F8FAFC")

    # Panel 3: RoleStatus (ENABLED, DISABLED)
    c.rect(30, 480, 765, 365, fill="#F8FAFC", stroke="#94A3B8", stroke_width=1.6, rx=8)
    c.text(48, 491, "3. 全局角色启停与删除生命周期 — RoleStatus (ENABLED / DISABLED)", size=14, style="bold")

    draw_init(66, 650)
    st_r_en = draw_state(115, 618, 205, 64, "ENABLED", "参与继承闭包与会话激活", "#EEF2FF", "#4338CA")
    st_r_dis = draw_state(395, 618, 205, 64, "DISABLED", "截断经该节点的继承路径", "#FEF3C7", "#D97706")
    draw_final(752, 650)

    c.line(75, 650, st_r_en.x, 650, stroke="#0F172A", stroke_width=1.9)
    c.arrow_open(75, 650, st_r_en.x, 650, color="#0F172A")

    c.polyline([(217, 618), (217, 570), (497, 570), (497, 618)], stroke="#1E293B", stroke_width=1.8)
    c.arrow_open(497, 570, 497, 618, color="#1E293B")
    c.text(357, 546, "disableRole [notBuiltin and preservesSuperAdmin] / bumpClosureVersion", size=11, style="bold", anchor="middle", bg_halo="#F8FAFC")

    c.polyline([(497, 682), (497, 735), (217, 735), (217, 682)], stroke="#1E293B", stroke_width=1.8)
    c.arrow_open(217, 735, 217, 682, color="#1E293B")
    c.text(357, 745, "enableRole [allEnabledSystemsCompliant] / bumpClosureVersion", size=11, style="bold", anchor="middle", bg_halo="#F8FAFC")

    c.line(st_r_dis.x2, 650, 740, 650, stroke="#B91C1C", stroke_width=1.8)
    c.arrow_open(st_r_dis.x2, 650, 740, 650, color="#B91C1C")
    c.text(672, 612, "deleteRole", size=11, style="bold", fill="#991B1B", anchor="middle", bg_halo="#F8FAFC")
    c.text(672, 629, "[noReferences]", size=11, style="bold", fill="#991B1B", anchor="middle", bg_halo="#F8FAFC")

    # Panel 4: ConstraintRule status
    c.rect(825, 480, 765, 365, fill="#F8FAFC", stroke="#94A3B8", stroke_width=1.6, rx=8)
    c.text(843, 491, "4. RBAC2 约束规则生命周期 — ConstraintTargetStatus (ENABLED / DISABLED)", size=14, style="bold")

    draw_init(862, 650)
    st_c_en = draw_state(912, 618, 205, 64, "ENABLED", "由评估器注册表多态执行", "#ECFDF5", "#059669")
    st_c_dis = draw_state(1192, 618, 205, 64, "DISABLED", "暂停评估；可删除释放编码", "#FEF3C7", "#D97706")
    draw_final(1548, 650)

    c.line(871, 650, st_c_en.x, 650, stroke="#0F172A", stroke_width=1.9)
    c.arrow_open(871, 650, st_c_en.x, 650, color="#0F172A")

    c.polyline([(1014, 618), (1014, 570), (1294, 570), (1294, 618)], stroke="#1E293B", stroke_width=1.8)
    c.arrow_open(1294, 570, 1294, 618, color="#1E293B")
    c.text(1154, 546, "disableConstraintRule / 按归属更新版本", size=11, style="bold", anchor="middle", bg_halo="#F8FAFC")

    c.polyline([(1294, 682), (1294, 735), (1014, 735), (1014, 682)], stroke="#1E293B", stroke_width=1.8)
    c.arrow_open(1014, 735, 1014, 682, color="#1E293B")
    c.text(1154, 745, "enableConstraintRule [存量授权与单角色闭包合规]", size=11, style="bold", anchor="middle", bg_halo="#F8FAFC")

    c.line(st_c_dis.x2, 650, 1536, 650, stroke="#B91C1C", stroke_width=1.8)
    c.arrow_open(st_c_dis.x2, 650, 1536, 650, color="#B91C1C")
    c.text(1468, 626, "deleteDisabledRule", size=11, style="bold", fill="#991B1B", anchor="middle", bg_halo="#F8FAFC")

    c.save(OUTPUT_DIR / "state-machines-rbac3.svg", OUTPUT_DIR / "state-machines-rbac3.png")


def build_database_er() -> None:
    c = DualCanvas(1620, 1080, bg="#FFFFFF")
    c.rect(0, 0, 1620, 68, fill="#F8FAFC", stroke="none", stroke_width=0, layer="under")
    c.line(0, 68, 1620, 68, stroke="#CBD5E1", stroke_width=1.5, layer="under")
    c.text(30, 14, "RBAC3 多存储物理架构与 21 张权威关系表 ER 总览图", size=20, style="bold")
    c.text(30, 42, "关系数据库 21 张表（28 条外键，JPA + R2DBC 共库） + MongoDB 3 个结构化日志集合 + Redis 双层缓存键空间", size=12, fill="#334155")

    # 右上角表色块图例
    c.rect(1148, 10, 444, 48, fill="#FFFFFF", stroke="#94A3B8", stroke_width=1.4, rx=6)
    c.rect(1160, 18, 14, 12, fill="#FEF2F2", stroke="#DC2626", stroke_width=1.6)
    c.text(1180, 16, "三表逐行 HMAC 防篡改", size=11, style="bold", fill="#991B1B")
    c.rect(1332, 18, 14, 12, fill="#ECFDF5", stroke="#059669", stroke_width=1.6)
    c.text(1352, 16, "RBAC2 多态约束域 (OCP)", size=11, style="bold", fill="#065F46")
    c.rect(1160, 38, 14, 12, fill="#EEF2FF", stroke="#4338CA", stroke_width=1.6)
    c.text(1180, 36, "全局角色与无环继承 DAG", size=11, style="bold", fill="#312E81")
    c.rect(1332, 38, 14, 12, fill="#FAF5FF", stroke="#7C3AED", stroke_width=1.6)
    c.text(1352, 36, "按 requestId 幂等业务审计", size=11, style="bold", fill="#5B21B6")

    tables = [
        # Row 1: 系统与组织用户域 (5 tables)
        (40, 88, 285, "1. sys_system", "#EFF6FF", "#1D4ED8", ["PK id: BIGINT", "UQ code: VARCHAR(64)", "status / system_grant_version", "version: BIGINT"]),
        (355, 88, 290, "2. sys_system_constraint_switch", "#EFF6FF", "#1D4ED8", ["PK,FK system_id -> constraint_owner", "PK category: VARCHAR(40)", "enabled: BOOLEAN", "version: BIGINT"]),
        (675, 88, 285, "3. sys_department", "#EFF6FF", "#1D4ED8", ["PK id: BIGINT", "FK parent_id -> sys_department", "UQ code / path ('/1/.../')", "status / version"]),
        (990, 88, 295, "4. sys_user [BCrypt+AES+HMAC]", "#FEF2F2", "#DC2626", ["PK id / UQ subject / UQ username", "password_hash (BCrypt <=72B)", "name/phone/no_ciphertext (AES-GCM)", "token_version / integrity_mac"]),
        (1315, 88, 265, "5. sys_department_allowed_role", "#EFF6FF", "#1D4ED8", ["PK id: BIGINT", "FK department_id -> sys_dept", "FK role_id -> sys_role", "UQ (department_id, role_id)"]),

        # Row 2: 全局角色、继承图与跨系统赋权域 (5 tables)
        (40, 260, 285, "6. sys_user_role [关系 HMAC]", "#FEF2F2", "#DC2626", ["PK id: BIGINT", "FK user_id -> sys_user", "FK role_id -> sys_role", "integrity_mac: CHAR(64)"]),
        (355, 260, 290, "7. sys_role", "#EEF2FF", "#4338CA", ["PK id: BIGINT", "UQ code: VARCHAR(64)", "status / builtin: BOOLEAN", "closure_version / version"]),
        (675, 260, 285, "8. sys_role_hierarchy [全局 DAG]", "#EEF2FF", "#4338CA", ["PK,FK senior_role_id -> sys_role", "PK,FK junior_role_id -> sys_role", "CHECK (senior <> junior)", "(无 system_id，全局跨系统共享)"]),
        (990, 260, 295, "9. sys_role_ui_resource [HMAC]", "#FEF2F2", "#DC2626", ["PK,FK system_id -> sys_system", "PK,FK role_id -> sys_role", "PK,FK ui_resource_id -> sys_ui", "integrity_mac: CHAR(64)"]),
        (1315, 260, 265, "19. sys_grant_version", "#FEF3C7", "#D97706", ["PK id: SMALLINT (固定 id=1)", "version: BIGINT", "(仅全局继承图、静态/权限角色数", "约束及最后超管缩权按序加锁)"]),

        # Row 3: RBAC2 多态约束与会话令牌域 (5 tables)
        (40, 432, 285, "10. sys_constraint_rule [OCP]", "#ECFDF5", "#059669", ["PK id / FK system_id -> constraint_owner", "code / dimension / kind", "scope: VARCHAR(40) (开放扩展)", "min_count / max_count / status"]),
        (355, 432, 290, "11. sys_constraint_role_member", "#ECFDF5", "#059669", ["PK,FK constraint_id -> rule", "PK,FK role_id -> sys_role", "member_role (MUTEX / PREREQ", "/ DEPENDENT / TARGET)"]),
        (675, 432, 285, "12. sys_constraint_ui_member", "#ECFDF5", "#059669", ["PK,FK constraint_id -> rule", "PK,FK ui_resource_id -> sys_ui", "system_id (同系统强校验)", "member_role: VARCHAR(24)"]),
        (990, 432, 295, "13. sys_session", "#EFF6FF", "#1D4ED8", ["PK id: BIGINT", "FK user_id / FK system_id", "status (ACTIVE / REVOKED)", "expires_at / version"]),
        (1315, 432, 265, "14. sys_session_active_role", "#EFF6FF", "#1D4ED8", ["PK,FK session_id -> sys_session", "PK,FK role_id -> sys_role", "(仅存直接指派激活子集，", "不冗余存储继承得来子角色)"]),

        # Row 4: UI 资源树、API 映射、撤销与集中审计域 (5 tables)
        (40, 604, 285, "15. sys_ui_resource", "#F8FAFC", "#334155", ["PK id / FK system_id / parent_id", "type (DIRECTORY/MENU/BUTTON)", "code (LOGIN 根) / label_zh", "status / protected_core"]),
        (355, 604, 290, "16. sys_api_operation", "#F8FAFC", "#334155", ["PK id / FK system_id", "operation_id (含课程 80 操作)", "method + path_template", "access_policy / enabled"]),
        (675, 604, 285, "17. sys_ui_api_mapping", "#F8FAFC", "#334155", ["PK,FK system_id -> sys_system", "PK,FK ui_resource_id -> sys_ui", "PK,FK api_operation_id -> api", "(唯一受控 API 权限自动推导源)"]),
        (990, 604, 295, "18. sys_token_revocation", "#F8FAFC", "#334155", ["PK jti: VARCHAR(64)", "subject: VARCHAR(128)", "revoked_at / expires_at", "(登出与撤销令牌持久化黑名单)"]),
        (1315, 604, 265, "20. sys_audit_log [课程幂等]", "#FAF5FF", "#7C3AED", ["PK id / UQ request_id", "source_system_code / actor_id", "actor_name_ciphertext (AES)", "term_id / course_id / class_id"]),
        (40, 758, 1540, "21. sys_constraint_owner   ·   规则和开关共用的配置范围", "#ECFDF5", "#059669",
         ["PK id = 0   /   business_system_id = NULL     全局静态约束 · 4 种规则，共用 3 个类别开关",
          "PK id > 0   /   FK business_system_id = id -> sys_system.id     系统内约束 · 3 种会话规则和 4 种角色权限规则，共用 6 个类别开关"]),
    ]

    rects: List[BoxRect] = []
    for x, y, w, title, hfill, stroke, rows in tables:
        h = 30 + len(rows) * 18 + 10
        r = BoxRect(title, x, y, w, h)
        for prev in rects:
            if rects_overlap(prev, r, min_gap=14.0):
                raise AssertionError(f"ER 图表框重叠: {prev.id} vs {r.id}")
        rects.append(r)
        c.rect(x + 2, y + 2, w, h, fill="#E2E8F0", stroke="none", stroke_width=0, rx=4)
        c.rect(x, y, w, h, fill="#FFFFFF", stroke=stroke, stroke_width=1.75, rx=4)
        c.rect(x, y, w, 28, fill=hfill, stroke=stroke, stroke_width=1.75, rx=4)
        c.text(x + 10, y + 5, title, size=12, style="bold", fill="#0F172A")
        ry = y + 34
        for line_txt in rows:
            c.text(x + 10, ry, line_txt, size=11, style="mono", fill="#0F172A")
            ry += 18

    # 底部：MongoDB 3 集合与 Redis 键空间分区
    c.rect(40, 885, 755, 150, fill="#ECFDF5", stroke="#059669", stroke_width=1.6, rx=6)
    c.text(58, 898, "MongoDB 结构化日志中心（Spring Data MongoDB · 三套设计范式同步启用）", size=13, style="bold", fill="#065F46")
    c.text(58, 928, "1. rbac_operation_logs  : 按 traceId 串联 API/Service/Persistence 四层耗时，白名单脱敏，30 天 TTL 索引", size=11, style="mono")
    c.text(58, 954, "2. rbac_security_logs   : 登录连续失败锁定、HMAC_TAMPER_DETECTED 篡改阻断 CRITICAL 告警，180 天 TTL 索引", size=11, style="mono")
    c.text(58, 980, "3. rbac_audit_log_views : sys_audit_log 事务 afterCommit 异步投递的富文档检索视图（uq_request_id 幂等）", size=11, style="mono")
    c.text(58, 1006, "索引集: idx_op_trace_time | idx_sec_event_time | idx_audit_sys_course_time", size=11, fill="#047857")

    c.rect(825, 885, 755, 150, fill="#FEF2F2", stroke="#DC2626", stroke_width=1.6, rx=6)
    c.text(843, 898, "Redis 7 双层读缓存键空间（Spring Cache + 作用域角色闭包版本快照）", size=13, style="bold", fill="#991B1B")
    c.text(843, 928, "1. Spring Cache 声明式分区 : rbac:user-lookup | rbac:dept-page | rbac:dept-users | rbac:system-meta", size=11, style="mono")
    c.text(843, 954, "2. 作用域会话鉴权快照键   : rbac:authz:v2:{sys}:{sid}:tv{tv}:sv{sv}:sgv{sgv}:rc{activeClosureDigest}", size=11, style="mono")
    c.text(843, 980, "3. 增量失效保证 (NFR-03)  : 修改角色 R1 仅递增 R1 及其启用祖先 closure_version，无关角色会话 100% 命中", size=11, style="mono")
    c.text(843, 1006, "容错策略: Redis 故障捕获自动回源关系库；三表 HMAC 失配严格 Fail-closed 返回 503", size=11, fill="#991B1B")

    c.save(OUTPUT_DIR / "database-er-rbac3.svg", OUTPUT_DIR / "database-er-rbac3.png")


ALL_BUILDERS = [
    build_package_architecture,
    build_package_paradigms_diagram,
    build_domain_model,
    build_derivation_chain_diagram,
    build_state_machines,
    build_ocp_constraint_class_diagram,
    build_hierarchy_structured_class,
    build_hierarchy_structured_seq,
    build_grant_structured_seq,
    build_hierarchy_ddd_class,
    build_hierarchy_ddd_seq,
    build_grant_ddd_seq,
    build_hierarchy_fullpower_class,
    build_hierarchy_fullpower_seq,
    build_grant_fullpower_seq,
    build_reactive_fullpower_class,
    build_reactive_vs_mvc_seq,
    build_course_integration_seq,
    build_database_er,
]


def check_existing_outputs() -> None:
    for name in EXPECTED_DIAGRAMS:
        svg = OUTPUT_DIR / f"{name}.svg"
        png = OUTPUT_DIR / f"{name}.png"
        if not svg.is_file() or svg.stat().st_size < 500:
            raise AssertionError(f"缺失或损坏的 SVG 图文件: {svg}")
        if "<svg" not in svg.read_text(encoding="utf-8"):
            raise AssertionError(f"非法 SVG 内容: {svg}")
        if not png.is_file() or png.stat().st_size < 2000:
            raise AssertionError(f"缺失或损坏的 PNG 图文件: {png}")
        with png.open("rb") as f:
            sig = f.read(8)
        if sig != b"\x89PNG\r\n\x1a\n":
            raise AssertionError(f"非法 PNG 文件头: {png}")


def main() -> int:
    parser = argparse.ArgumentParser(description="RBAC3 代码锚定 UML 与架构设计图生成器")
    parser.add_argument("--check", action="store_true", help="校验源码锚点、几何规则与已生成的 SVG/PNG 图集完整性")
    args = parser.parse_args()

    verify_java_code_anchors()

    if args.check:
        check_existing_outputs()
        print(f"[OK] 源码符号锚点 ({len(CODE_ANCHORS)} 处) 与 {len(EXPECTED_DIAGRAMS)} 套 SVG/PNG 设计图校验全部通过。")
        return 0

    for builder_fn in ALL_BUILDERS:
        builder_fn()

    check_existing_outputs()
    print(f"[OK] 已成功生成并通过全部几何防重叠/防穿框自检：{len(EXPECTED_DIAGRAMS)} 套 SVG + PNG -> {OUTPUT_DIR}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
