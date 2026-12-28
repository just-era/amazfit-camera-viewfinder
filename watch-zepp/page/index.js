import { BasePage } from '@zeppos/zml/base-page'
import { createWidget, widget, prop, align, event } from '@zos/ui'
import { getDeviceInfo, SCREEN_SHAPE_SQUARE } from '@zos/device'
import { setPageBrightTime } from '@zos/display'
import {
  Vibrator,
  VIBRATOR_SCENE_SHORT_MIDDLE,
  Accelerometer,
  Gyroscope,
  FREQ_MODE_NORMAL,
  FREQ_MODE_HIGH
} from '@zos/sensor'
import { onDigitalCrown, offDigitalCrown } from '@zos/interaction'
import { rmSync } from '@zos/fs'

const devInfo = getDeviceInfo()
const SCREEN_W = devInfo.width || 480
const SCREEN_H = devInfo.height || 480
const IS_SQUARE = devInfo.screenShape === SCREEN_SHAPE_SQUARE
const SCALE = Math.min(SCREEN_W, SCREEN_H) / 480
function s(px) {
  return Math.max(1, Math.round(px * SCALE))
}

let vibrator = null
try {
  vibrator = new Vibrator()
} catch (e) {
  vibrator = null
}

let accel = null
let gyro = null

Page(
  BasePage({
    state: {
      widgets: {},
      gridWidgets: [],
      drawerWidgets: [],
      drawerOpen: false,
      gridEnabled: false,
      shakeEnabled: false,
      shakeCallback: null,
      shakeTimer: null,
      lastShakeMs: 0,
      shakeHits: 0,
      firstHitMs: 0,
      lastAccel: null,
      baselineMag: 0,
      pollTimer: null,
      reviewTimer: null,
      focusTimer: null,
      vibTimer: null,
      showingReview: false,
      statusInitialized: false,
      destroyed: false,
      frameSeq: 0,
      reviewSeq: 0,
      lastCaptureSeq: 0,
      lastCountdown: 0,
      camImgPath: '',
      revImgPath: '',
      awakeTicks: 0
    },

    onInit() {
      this.keepAwake()
      try {
        onDigitalCrown({
          callback: (_key, degree) => {
            if (this.state.destroyed) return
            if (degree > 0) {
              this.sendCmd('zoom_in')
            } else if (degree < 0) {
              this.sendCmd('zoom_out')
            }
          }
        })
      } catch (e) {}
    },

    keepAwake() {
      try {
        setPageBrightTime({ brightTime: 60000 })
      } catch (e) {}
    },

    vibrate(strong) {
      try {
        if (!vibrator) return
        if (this.state.vibTimer) {
          clearTimeout(this.state.vibTimer)
          this.state.vibTimer = null
        }
        vibrator.stop()
        vibrator.setMode(VIBRATOR_SCENE_SHORT_MIDDLE)
        vibrator.start()
        this.state.vibTimer = setTimeout(() => {
          try {
            vibrator.stop()
          } catch (e) {}
          this.state.vibTimer = null
        }, strong ? 280 : 120)
      } catch (e) {}
    },

    checkShakeSample() {
      if (this.state.destroyed || !this.state.shakeEnabled) return
      const now = Date.now()
      if (now - this.state.lastShakeMs < 2500) return

      let strongPeak = false

      // 1. Self-calibrating Accelerometer (firm intentional shake > 2.15G or sharp delta > 1.55G)
      if (accel) {
        try {
          const data = accel.getCurrent()
          if (data) {
            const x = Number(data.x) || 0
            const y = Number(data.y) || 0
            const z = Number(data.z) || 0
            const mag = Math.sqrt(x * x + y * y + z * z)
            if (mag > 0.01) {
              if (this.state.baselineMag <= 0) {
                this.state.baselineMag = mag
              } else {
                const base = this.state.baselineMag
                let delta = 0
                if (this.state.lastAccel) {
                  delta =
                    Math.abs(x - this.state.lastAccel.x) +
                    Math.abs(y - this.state.lastAccel.y) +
                    Math.abs(z - this.state.lastAccel.z)
                }
                if (mag > base * 2.15 || delta > base * 1.55) {
                  strongPeak = true
                } else {
                  this.state.baselineMag = base * 0.92 + mag * 0.08
                }
              }
              this.state.lastAccel = { x, y, z }
            }
          }
        } catch (e) {}
      }

      // 2. Gyroscope sharp wrist-flick (> 520 dps)
      if (!strongPeak && gyro) {
        try {
          const g = gyro.getCurrent()
          if (g) {
            const spin = Math.abs(Number(g.x) || 0) + Math.abs(Number(g.y) || 0) + Math.abs(Number(g.z) || 0)
            if (spin > 520) {
              strongPeak = true
            }
          }
        } catch (e) {}
      }

      if (strongPeak) {
        if (now - this.state.firstHitMs > 650) {
          this.state.firstHitMs = now
          this.state.shakeHits = 1
        } else {
          this.state.shakeHits++
        }
        if (this.state.shakeHits >= 2) {
          this.state.shakeHits = 0
          this.state.firstHitMs = 0
          this.state.lastShakeMs = now
          if (this.state.drawerOpen) {
            this.toggleDrawer()
          }
          this.sendCmd('shutter')
        }
      }
    },

    stopShakeSensors() {
      if (this.state.shakeTimer) {
        clearInterval(this.state.shakeTimer)
        this.state.shakeTimer = null
      }
      if (accel) {
        if (this.state.shakeCallback) {
          try { accel.offChange(this.state.shakeCallback) } catch (e) {}
        }
        try { accel.stop() } catch (e) {}
      }
      if (gyro) {
        if (this.state.shakeCallback) {
          try { gyro.offChange(this.state.shakeCallback) } catch (e) {}
        }
        try { gyro.stop() } catch (e) {}
      }
      this.state.shakeCallback = null
    },

    toggleShake() {
      this.vibrate(false)
      this.state.shakeEnabled = !this.state.shakeEnabled
      if (this.state.widgets.btnShake) {
        this.state.widgets.btnShake.setProperty(
          prop.COLOR,
          this.state.shakeEnabled ? 0x00ff88 : 0xe2e8f0
        )
        this.state.widgets.btnShake.setProperty(
          prop.TEXT,
          this.state.shakeEnabled ? 'Shake:ON' : 'Shake:OFF'
        )
      }

      if (this.state.shakeEnabled) {
        this.state.lastAccel = null
        this.state.baselineMag = 0
        this.state.shakeHits = 0
        this.state.firstHitMs = 0
        this.state.lastShakeMs = Date.now() - 1800 // 700ms grace period after toggle
        const cb = () => this.checkShakeSample()
        this.state.shakeCallback = cb

        try {
          if (!accel) accel = new Accelerometer()
          try { accel.setFreqMode(FREQ_MODE_HIGH) } catch (e) {}
          accel.onChange(cb)
          accel.start()
        } catch (e) {}

        try {
          if (!gyro) gyro = new Gyroscope()
          try { gyro.setFreqMode(FREQ_MODE_NORMAL) } catch (e) {}
          gyro.onChange(cb)
          gyro.start()
        } catch (e) {}

        // Polling fallback every 100ms in case firmware throttles onChange events
        if (this.state.shakeTimer) clearInterval(this.state.shakeTimer)
        this.state.shakeTimer = setInterval(() => this.checkShakeSample(), 100)

        if (this.state.widgets.statusText) {
          this.state.widgets.statusText.setProperty(prop.TEXT, 'Shake ON • Goyang jam')
        }
      } else {
        this.stopShakeSensors()
        if (this.state.widgets.statusText) {
          this.state.widgets.statusText.setProperty(prop.TEXT, 'Shake OFF')
        }
      }
    },

    toggleGrid() {
      this.state.gridEnabled = !this.state.gridEnabled
      const vis = this.state.gridEnabled
      for (let i = 0; i < this.state.gridWidgets.length; i++) {
        this.state.gridWidgets[i].setProperty(prop.VISIBLE, vis)
      }
      if (this.state.widgets.btnGrid) {
        this.state.widgets.btnGrid.setProperty(prop.COLOR, vis ? 0x00ff88 : 0xe2e8f0)
        this.state.widgets.btnGrid.setProperty(prop.TEXT, vis ? 'Grid:ON' : 'Grid:OFF')
      }
    },

    toggleDrawer() {
      this.state.drawerOpen = !this.state.drawerOpen
      const vis = this.state.drawerOpen
      for (let i = 0; i < this.state.drawerWidgets.length; i++) {
        this.state.drawerWidgets[i].setProperty(prop.VISIBLE, vis)
      }
      if (this.state.widgets.btnMenu) {
        this.state.widgets.btnMenu.setProperty(prop.COLOR, vis ? 0xffd60a : 0xffffff)
      }
    },

    build() {
      const midY = Math.round(SCREEN_H / 2)
      const btnSz = s(46)
      const cx = Math.round(SCREEN_W / 2)
      const cy = Math.round(SCREEN_H / 2)

      // 1. Base OLED black background
      createWidget(widget.FILL_RECT, {
        x: 0,
        y: 0,
        w: SCREEN_W,
        h: SCREEN_H,
        color: 0x05080d
      })

      // 2. Full-screen Live Camera Viewfinder image (tap anywhere to focus)
      this.state.widgets.camImg = createWidget(widget.IMG, {
        x: 0,
        y: 0,
        w: SCREEN_W,
        h: SCREEN_H,
        auto_scale: true,
        src: 'cam_bg.png'
      })
      this.state.widgets.camImg.addEventListener(event.CLICK_UP, (info) => {
        if (this.state.drawerOpen) {
          this.toggleDrawer()
          return
        }
        if (!info) return
        const nx = Math.max(0, Math.min(1, info.x / SCREEN_W))
        const ny = Math.max(0, Math.min(1, info.y / SCREEN_H))
        this.showFocusBox(info.x, info.y)
        this.sendTap(nx, ny)
      })

      // 3. Rule-of-Thirds Grid overlay (hidden by default)
      const g1 = createWidget(widget.FILL_RECT, { x: Math.round(SCREEN_W / 3), y: 0, w: 1, h: SCREEN_H, color: 0xffffff, alpha: 75 })
      const g2 = createWidget(widget.FILL_RECT, { x: Math.round((SCREEN_W * 2) / 3), y: 0, w: 1, h: SCREEN_H, color: 0xffffff, alpha: 75 })
      const g3 = createWidget(widget.FILL_RECT, { x: 0, y: Math.round(SCREEN_H / 3), w: SCREEN_W, h: 1, color: 0xffffff, alpha: 75 })
      const g4 = createWidget(widget.FILL_RECT, { x: 0, y: Math.round((SCREEN_H * 2) / 3), w: SCREEN_W, h: 1, color: 0xffffff, alpha: 75 })
      this.state.gridWidgets = [g1, g2, g3, g4]
      for (let i = 0; i < this.state.gridWidgets.length; i++) {
        this.state.gridWidgets[i].setProperty(prop.VISIBLE, false)
      }

      // 4. Center crosshair + Horizon level bar
      createWidget(widget.FILL_RECT, { x: cx - s(14), y: cy - 1, w: s(28), h: 2, color: 0xffffff, alpha: 95 })
      createWidget(widget.FILL_RECT, { x: cx - 1, y: cy - s(14), w: 2, h: s(28), color: 0xffffff, alpha: 95 })
      this.state.widgets.horizonBar = createWidget(widget.FILL_RECT, {
        x: cx - s(30),
        y: cy + s(18),
        w: s(60),
        h: s(3),
        color: 0x00ff88,
        alpha: 170
      })

      // Tap-to-focus box
      this.state.widgets.focusBox = createWidget(widget.STROKE_RECT, {
        x: cx - s(24),
        y: cy - s(24),
        w: s(48),
        h: s(48),
        line_width: 2,
        color: 0x00e5ff
      })
      this.state.widgets.focusBox.setProperty(prop.VISIBLE, false)

      // 5. TOP TRANSLUCENT GLASS PILL (Status + Filter + Meta)
      const topW = IS_SQUARE ? SCREEN_W - s(24) : s(252)
      const topH = s(56)
      const topX = Math.round((SCREEN_W - topW) / 2)
      const topY = IS_SQUARE ? s(10) : s(24)

      createWidget(widget.FILL_RECT, {
        x: topX,
        y: topY,
        w: topW,
        h: topH,
        radius: Math.round(topH / 2),
        color: 0x0a1322,
        alpha: 185
      })
      createWidget(widget.STROKE_RECT, {
        x: topX,
        y: topY,
        w: topW,
        h: topH,
        radius: Math.round(topH / 2),
        line_width: 2,
        color: 0x38506e
      })

      this.state.widgets.statusText = createWidget(widget.TEXT, {
        x: topX + s(12),
        y: topY + s(4),
        w: topW - s(24),
        h: s(26),
        color: 0xffffff,
        text_size: s(17),
        align_h: align.CENTER_H,
        align_v: align.CENTER_V,
        text: 'Menghubungkan HP...'
      })

      this.state.widgets.metaText = createWidget(widget.TEXT, {
        x: topX + s(12),
        y: topY + s(28),
        w: topW - s(24),
        h: s(22),
        color: 0x00e5ff,
        text_size: s(14),
        align_h: align.CENTER_H,
        align_v: align.CENTER_V,
        text: 'Buka App Amazfit Camera'
      })

      // 6. MID-LEFT CONTROLS: Timer (0/3/5/10s) & Flash/Torch
      const leftX = IS_SQUARE ? s(10) : s(16)
      this.state.widgets.btnTimer = createWidget(widget.BUTTON, {
        x: leftX,
        y: midY - btnSz - s(6),
        w: btnSz,
        h: btnSz,
        radius: Math.round(btnSz / 2),
        normal_color: 0x0a1322,
        press_color: 0xff6d00,
        color: 0xe2e8f0,
        text_size: s(16),
        text: '0s',
        click_func: () => this.sendCmd('timer')
      })

      this.state.widgets.btnFlash = createWidget(widget.BUTTON, {
        x: leftX,
        y: midY + s(6),
        w: btnSz,
        h: btnSz,
        radius: Math.round(btnSz / 2),
        normal_color: 0x0a1322,
        press_color: 0xffd60a,
        color: 0x94a3b8,
        text_size: s(18),
        text: '⚡',
        click_func: () => this.sendCmd('flash')
      })

      // 7. MID-RIGHT CONTROLS: Zoom + / - (long press + cycles 0.5x/1x/2x)
      const rightX = SCREEN_W - (IS_SQUARE ? s(10) : s(16)) - btnSz
      createWidget(widget.BUTTON, {
        x: rightX,
        y: midY - btnSz - s(6),
        w: btnSz,
        h: btnSz,
        radius: Math.round(btnSz / 2),
        normal_color: 0x0a1322,
        press_color: 0x00a8ff,
        color: 0xffffff,
        text_size: s(24),
        text: '+',
        click_func: () => this.sendCmd('zoom_in'),
        longpress_func: () => this.sendCmd('lens_zoom')
      })

      createWidget(widget.BUTTON, {
        x: rightX,
        y: midY + s(6),
        w: btnSz,
        h: btnSz,
        radius: Math.round(btnSz / 2),
        normal_color: 0x0a1322,
        press_color: 0x00a8ff,
        color: 0xffffff,
        text_size: s(24),
        text: '-',
        click_func: () => this.sendCmd('zoom_out')
      })

      // 8. BOTTOM TRANSLUCENT DOCK: REC | SHUTTER (tap=foto, hold=burst) | PRO MENU (⚙)
      const dockW = IS_SQUARE ? SCREEN_W - s(24) : s(258)
      const dockH = s(76)
      const dockX = Math.round((SCREEN_W - dockW) / 2)
      const dockY = SCREEN_H - dockH - (IS_SQUARE ? s(10) : s(22))

      createWidget(widget.FILL_RECT, {
        x: dockX,
        y: dockY,
        w: dockW,
        h: dockH,
        radius: Math.round(dockH / 2),
        color: 0x0a1322,
        alpha: 190
      })
      createWidget(widget.STROKE_RECT, {
        x: dockX,
        y: dockY,
        w: dockW,
        h: dockH,
        radius: Math.round(dockH / 2),
        line_width: 2,
        color: 0x38506e
      })

      const sideBtnSz = s(48)
      const shutterSz = s(62)
      const sideY = dockY + Math.round((dockH - sideBtnSz) / 2)
      const shutterY = dockY + Math.round((dockH - shutterSz) / 2)

      this.state.widgets.btnRec = createWidget(widget.BUTTON, {
        x: dockX + s(14),
        y: sideY,
        w: sideBtnSz,
        h: sideBtnSz,
        radius: Math.round(sideBtnSz / 2),
        normal_color: 0x1e293b,
        press_color: 0xff3b30,
        color: 0xff5252,
        text_size: s(16),
        text: 'REC',
        click_func: () => this.sendCmd('record')
      })

      createWidget(widget.BUTTON, {
        x: Math.round((SCREEN_W - shutterSz) / 2),
        y: shutterY,
        w: shutterSz,
        h: shutterSz,
        radius: Math.round(shutterSz / 2),
        normal_color: 0xffffff,
        press_color: 0xff6d00,
        color: 0x0a1322,
        text_size: s(24),
        text: '●',
        click_func: () => this.sendCmd('shutter'),
        longpress_func: () => this.sendCmd('burst')
      })

      this.state.widgets.btnMenu = createWidget(widget.BUTTON, {
        x: dockX + dockW - s(14) - sideBtnSz,
        y: sideY,
        w: sideBtnSz,
        h: sideBtnSz,
        radius: Math.round(sideBtnSz / 2),
        normal_color: 0x1e293b,
        press_color: 0x00a8ff,
        color: 0xffffff,
        text_size: s(20),
        text: '⚙',
        click_func: () => this.toggleDrawer()
      })

      // 9. PRO CONTROLS DRAWER (Film Filters, Flip, EV, Burst, Interval, Ratio, Grain, Frame, Grid, Shake, Dim, Mirror)
      this.buildProDrawer(cx, cy)

      // 10. Quick Review Badge
      this.state.widgets.reviewBadge = createWidget(widget.TEXT, {
        x: cx - s(80),
        y: cy + s(60),
        w: s(160),
        h: s(32),
        color: 0x00ff88,
        text_size: s(18),
        align_h: align.CENTER_H,
        align_v: align.CENTER_V,
        text: ''
      })
      this.state.widgets.reviewBadge.setProperty(prop.VISIBLE, false)

      // 11. Center big countdown text (3, 2, 1)
      this.state.widgets.countdownText = createWidget(widget.TEXT, {
        x: cx - s(60),
        y: cy - s(60),
        w: s(120),
        h: s(120),
        color: 0xffd60a,
        text_size: s(82),
        align_h: align.CENTER_H,
        align_v: align.CENTER_V,
        text: ''
      })
      this.state.widgets.countdownText.setProperty(prop.VISIBLE, false)

      this.schedulePoll(200)
    },

    buildProDrawer(cx, cy) {
      const panelW = s(310)
      const panelH = s(230)
      const px = cx - Math.round(panelW / 2)
      const py = cy - Math.round(panelH / 2)

      const bg = createWidget(widget.FILL_RECT, {
        x: px,
        y: py,
        w: panelW,
        h: panelH,
        radius: s(24),
        color: 0x080f1c,
        alpha: 235
      })
      const border = createWidget(widget.STROKE_RECT, {
        x: px,
        y: py,
        w: panelW,
        h: panelH,
        radius: s(24),
        line_width: 2,
        color: 0x38506e
      })
      this.state.drawerWidgets.push(bg, border)

      const cols = 3
      const cellW = s(92)
      const cellH = s(44)
      const gapX = s(8)
      const gapY = s(8)
      const startX = px + s(10)
      const startY = py + s(14)

      const addItem = (idx, key, label, color, onClick) => {
        const r = Math.floor(idx / cols)
        const c = idx % cols
        const bx = startX + c * (cellW + gapX)
        const by = startY + r * (cellH + gapY)
        const btn = createWidget(widget.BUTTON, {
          x: bx,
          y: by,
          w: cellW,
          h: cellH,
          radius: s(14),
          normal_color: 0x162235,
          press_color: 0x00a8ff,
          color: color,
          text_size: s(13),
          text: label,
          click_func: onClick
        })
        if (key) this.state.widgets[key] = btn
        this.state.drawerWidgets.push(btn)
      }

      addItem(0, 'btnFilter', '🎨 NORM', 0x00e5ff, () => this.sendCmd('filter'))
      addItem(1, null, '🔄 FLIP', 0xffffff, () => this.sendCmd('flip'))
      addItem(2, 'btnRatio', '4:3', 0xffffff, () => this.sendCmd('ratio'))
      addItem(3, null, 'EV −', 0xffd60a, () => this.sendCmd('ev_down'))
      addItem(4, null, 'EV +', 0xffd60a, () => this.sendCmd('ev_up'))
      addItem(5, null, '📸 Burst', 0xff8a65, () => { this.toggleDrawer(); this.sendCmd('burst') })
      addItem(6, 'btnInterval', 'Int:OFF', 0x94a3b8, () => this.sendCmd('interval'))
      addItem(7, 'btnGrain', 'Grain', 0x94a3b8, () => this.sendCmd('grain'))
      addItem(8, 'btnFrame', 'Frame', 0x94a3b8, () => this.sendCmd('watermark'))
      addItem(9, 'btnGrid', 'Grid:OFF', 0xe2e8f0, () => this.toggleGrid())
      addItem(10, 'btnShake', 'Shake:OFF', 0xe2e8f0, () => this.toggleShake())
      addItem(11, 'btnDim', '🌙 Dim', 0x94a3b8, () => this.sendCmd('dim'))

      for (let i = 0; i < this.state.drawerWidgets.length; i++) {
        this.state.drawerWidgets[i].setProperty(prop.VISIBLE, false)
      }
    },

    showFocusBox(x, y) {
      const box = this.state.widgets.focusBox
      if (!box) return
      const sz = s(48)
      box.setProperty(prop.MORE, {
        x: Math.max(0, Math.min(SCREEN_W - sz, Math.round(x - sz / 2))),
        y: Math.max(0, Math.min(SCREEN_H - sz, Math.round(y - sz / 2))),
        w: sz,
        h: sz,
        line_width: 2,
        color: 0x00e5ff
      })
      box.setProperty(prop.VISIBLE, true)
      if (this.state.focusTimer) clearTimeout(this.state.focusTimer)
      this.state.focusTimer = setTimeout(() => {
        if (!this.state.destroyed && this.state.widgets.focusBox) {
          this.state.widgets.focusBox.setProperty(prop.VISIBLE, false)
        }
      }, 1400)
    },

    onReceivedFile(file) {
      if (!file) return
      file.on('change', (ev) => {
        if (this.state.destroyed) return
        const readyState = ev && ev.data ? ev.data.readyState : ''
        if (readyState === 'transferred' && file.filePath) {
          const params = file.params || {}
          if (params.type === 'review') {
            if (params.seq) {
              this.state.reviewSeq = parseInt(params.seq, 10) || this.state.reviewSeq + 1
            }
            this.showReviewThumbnail(file.filePath)
          } else {
            if (params.seq) {
              this.state.frameSeq = parseInt(params.seq, 10) || this.state.frameSeq + 1
            }
            if (!this.state.showingReview) {
              this.showCameraFrame(file.filePath)
            } else {
              try { rmSync({ path: file.filePath }) } catch (e) {}
            }
          }
        }
      })
    },

    showReviewThumbnail(filePath) {
      const prevRev = this.state.revImgPath
      this.state.revImgPath = filePath
      this.state.showingReview = true
      if (this.state.widgets.camImg) {
        this.state.widgets.camImg.setProperty(prop.MORE, {
          x: 0,
          y: 0,
          w: SCREEN_W,
          h: SCREEN_H,
          auto_scale: true,
          src: filePath
        })
      }
      if (this.state.widgets.reviewBadge) {
        this.state.widgets.reviewBadge.setProperty(prop.TEXT, '✓ Tersimpan')
        this.state.widgets.reviewBadge.setProperty(prop.VISIBLE, true)
      }
      if (prevRev && prevRev !== filePath) {
        try { rmSync({ path: prevRev }) } catch (e) {}
      }
      if (this.state.reviewTimer) clearTimeout(this.state.reviewTimer)
      this.state.reviewTimer = setTimeout(() => {
        this.state.showingReview = false
        if (!this.state.destroyed && this.state.widgets.reviewBadge) {
          this.state.widgets.reviewBadge.setProperty(prop.TEXT, '')
          this.state.widgets.reviewBadge.setProperty(prop.VISIBLE, false)
        }
      }, 2400)
    },

    showCameraFrame(filePath) {
      const prevPath = this.state.camImgPath
      this.state.camImgPath = filePath
      if (this.state.widgets.camImg) {
        this.state.widgets.camImg.setProperty(prop.MORE, {
          x: 0,
          y: 0,
          w: SCREEN_W,
          h: SCREEN_H,
          auto_scale: true,
          src: filePath
        })
      }
      if (prevPath && prevPath !== filePath) {
        try {
          rmSync({ path: prevPath })
        } catch (e) {}
      }
    },

    sendCmd(action) {
      this.vibrate(false)
      this.keepAwake()
      this.request({ method: 'SEND_CMD', action: action })
        .then((res) => {
          if (res && res.ok && res.data) {
            this.applyStatus(res.data)
          }
        })
        .catch(() => {})
    },

    sendTap(nx, ny) {
      this.vibrate(false)
      this.keepAwake()
      this.request({ method: 'SEND_CMD', action: 'tap', x: nx, y: ny })
        .then((res) => {
          if (res && res.ok && res.data) {
            this.applyStatus(res.data)
          }
        })
        .catch(() => {})
    },

    schedulePoll(delayMs) {
      if (this.state.destroyed) return
      if (this.state.pollTimer) clearTimeout(this.state.pollTimer)
      this.state.pollTimer = setTimeout(() => this.pollStatus(), delayMs)
    },

    pollStatus() {
      if (this.state.destroyed) return
      this.state.awakeTicks++
      if (this.state.awakeTicks >= 60) {
        this.state.awakeTicks = 0
        this.keepAwake()
      }
      this.request({
        method: 'GET_STATUS',
        frameSeq: this.state.frameSeq,
        reviewSeq: this.state.reviewSeq
      })
        .then((res) => {
          if (this.state.destroyed) return
          if (res && res.ok && res.data) {
            this.applyStatus(res.data)
          } else {
            const err = (res && res.error) || 'Buka App Kamera HP'
            this.state.widgets.statusText.setProperty(prop.TEXT, err.slice(0, 22))
          }
          this.schedulePoll(450)
        })
        .catch(() => {
          if (this.state.destroyed) return
          this.state.widgets.statusText.setProperty(prop.TEXT, 'Buka App Kamera HP')
          this.schedulePoll(1200)
        })
    },

    applyStatus(d) {
      const w = this.state.widgets
      const lens = d.lens === 'front' ? 'Depan' : 'Blk'
      const zoom = typeof d.zoom === 'number' ? d.zoom.toFixed(1) + 'x' : '1.0x'
      const flash = String(d.flash || 'off').toUpperCase()
      const fCode = String(d.filterCode || 'NORM')
      const evNum = typeof d.ev === 'number' ? d.ev : 0
      const evStr = (evNum > 0.05 ? '+' : '') + evNum.toFixed(1)

      if (d.recording) {
        const sec = d.recSec || 0
        const mm = String(Math.floor(sec / 60)).padStart(2, '0')
        const ss = String(sec % 60).padStart(2, '0')
        w.statusText.setProperty(prop.COLOR, 0xff5252)
        w.statusText.setProperty(prop.TEXT, '● REC ' + mm + ':' + ss)
        w.btnRec.setProperty(prop.TEXT, 'STOP')
      } else {
        w.statusText.setProperty(prop.COLOR, 0xffffff)
        w.statusText.setProperty(prop.TEXT, String(d.status || 'Siap').slice(0, 20))
        w.btnRec.setProperty(prop.TEXT, 'REC')
      }

      w.metaText.setProperty(prop.TEXT, lens + '•' + zoom + '•' + fCode + '•EV' + evStr)

      const tSec = d.timerSec || 0
      w.btnTimer.setProperty(prop.TEXT, tSec + 's')
      w.btnTimer.setProperty(prop.COLOR, tSec > 0 ? 0xff8a65 : 0xe2e8f0)

      w.btnFlash.setProperty(prop.TEXT, flash === 'TORCH' ? '🔦' : '⚡')
      w.btnFlash.setProperty(
        prop.COLOR,
        flash === 'ON' ? 0xffd60a : flash === 'AUTO' ? 0x00e5ff : flash === 'TORCH' ? 0xff8a65 : 0x94a3b8
      )

      // Horizon level indicator
      const tilt = typeof d.tilt === 'number' ? d.tilt : 0
      if (w.horizonBar) {
        const isLevel = Math.abs(tilt) <= 2
        w.horizonBar.setProperty(prop.COLOR, isLevel ? 0x00ff88 : 0xffd60a)
      }

      // Sync drawer buttons
      if (w.btnFilter) w.btnFilter.setProperty(prop.TEXT, '🎨 ' + fCode)
      if (w.btnRatio) w.btnRatio.setProperty(prop.TEXT, String(d.ratio || '4:3'))
      if (w.btnInterval) {
        const iSec = d.intervalSec || 0
        w.btnInterval.setProperty(prop.TEXT, iSec > 0 ? 'Int:' + iSec + 's' : 'Int:OFF')
        w.btnInterval.setProperty(prop.COLOR, iSec > 0 ? 0x00ff88 : 0x94a3b8)
      }
      if (w.btnGrain) w.btnGrain.setProperty(prop.COLOR, d.grain ? 0xffd60a : 0x94a3b8)
      if (w.btnFrame) w.btnFrame.setProperty(prop.COLOR, d.watermark ? 0xffd60a : 0x94a3b8)
      if (w.btnDim) w.btnDim.setProperty(prop.COLOR, d.dim ? 0x00e5ff : 0x94a3b8)

      const cd = d.countdown || 0
      if (cd > 0) {
        w.countdownText.setProperty(prop.TEXT, String(cd))
        w.countdownText.setProperty(prop.VISIBLE, true)
        if (cd !== this.state.lastCountdown) {
          this.state.lastCountdown = cd
          this.vibrate(false)
        }
      } else {
        this.state.lastCountdown = 0
        w.countdownText.setProperty(prop.TEXT, '')
        w.countdownText.setProperty(prop.VISIBLE, false)
      }

      const capSeq = d.captureSeq || 0
      if (!this.state.statusInitialized) {
        this.state.statusInitialized = true
        this.state.lastCaptureSeq = capSeq
      } else if (capSeq > this.state.lastCaptureSeq) {
        this.state.lastCaptureSeq = capSeq
        this.vibrate(true)
      }
    },

    onDestroy() {
      this.state.destroyed = true
      if (this.state.pollTimer) {
        clearTimeout(this.state.pollTimer)
        this.state.pollTimer = null
      }
      if (this.state.reviewTimer) {
        clearTimeout(this.state.reviewTimer)
        this.state.reviewTimer = null
      }
      if (this.state.focusTimer) {
        clearTimeout(this.state.focusTimer)
        this.state.focusTimer = null
      }
      if (this.state.vibTimer) {
        clearTimeout(this.state.vibTimer)
        this.state.vibTimer = null
      }
      try {
        offDigitalCrown()
      } catch (e) {}
      try {
        if (vibrator) vibrator.stop()
      } catch (e) {}
      try {
        this.stopShakeSensors()
      } catch (e) {}
      if (this.state.camImgPath) {
        try {
          rmSync({ path: this.state.camImgPath })
        } catch (e) {}
        this.state.camImgPath = ''
      }
      if (this.state.revImgPath) {
        try {
          rmSync({ path: this.state.revImgPath })
        } catch (e) {}
        this.state.revImgPath = ''
      }
    }
  })
)
