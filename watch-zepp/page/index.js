import { BasePage } from '@zeppos/zml/base-page'
import { createWidget, widget, prop, align } from '@zos/ui'
import { getDeviceInfo, SCREEN_SHAPE_SQUARE } from '@zos/device'
import { setPageBrightTime } from '@zos/display'
import { Vibrator, VIBRATOR_SCENE_SHORT_MIDDLE, VIBRATOR_SCENE_STRONG_REMINDER } from '@zos/sensor'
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

Page(
  BasePage({
    state: {
      widgets: {},
      pollTimer: null,
      destroyed: false,
      frameSeq: 0,
      lastCaptureSeq: 0,
      lastCountdown: 0,
      camImgPath: '',
      awakeTicks: 0
    },

    onInit() {
      this.keepAwake()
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
        }, strong ? 300 : 150)
      } catch (e) {}
    },

    build() {
      const midY = Math.round(SCREEN_H / 2)
      const btnSz = s(48)

      // 1. Base OLED black background
      createWidget(widget.FILL_RECT, {
        x: 0,
        y: 0,
        w: SCREEN_W,
        h: SCREEN_H,
        color: 0x05080d
      })

      // 2. Full-screen Live Camera Viewfinder image
      this.state.widgets.camImg = createWidget(widget.IMG, {
        x: 0,
        y: 0,
        w: SCREEN_W,
        h: SCREEN_H,
        auto_scale: true,
        src: 'cam_bg.png'
      })

      // 3. Subtle center focus crosshair
      const cx = Math.round(SCREEN_W / 2)
      const cy = Math.round(SCREEN_H / 2)
      createWidget(widget.FILL_RECT, { x: cx - s(14), y: cy - 1, w: s(28), h: 2, color: 0xffffff, alpha: 95 })
      createWidget(widget.FILL_RECT, { x: cx - 1, y: cy - s(14), w: 2, h: s(28), color: 0xffffff, alpha: 95 })

      // 4. TOP TRANSLUCENT GLASS PILL (Status + Flash + Lens info)
      const topW = IS_SQUARE ? SCREEN_W - s(24) : s(240)
      const topH = s(56)
      const topX = Math.round((SCREEN_W - topW) / 2)
      const topY = IS_SQUARE ? s(10) : s(28)

      createWidget(widget.FILL_RECT, {
        x: topX,
        y: topY,
        w: topW,
        h: topH,
        radius: Math.round(topH / 2),
        color: 0x0a1322,
        alpha: 175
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
        text_size: s(18),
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
        text_size: s(15),
        align_h: align.CENTER_H,
        align_v: align.CENTER_V,
        text: 'Buka App Amazfit Camera'
      })

      // 5. MID-LEFT CONTROLS: Timer 3s & Flash
      const leftX = IS_SQUARE ? s(12) : s(18)
      createWidget(widget.BUTTON, {
        x: leftX,
        y: midY - btnSz - s(6),
        w: btnSz,
        h: btnSz,
        radius: Math.round(btnSz / 2),
        normal_color: 0x0a1322,
        press_color: 0xff6d00,
        color: 0xff8a65,
        text_size: s(18),
        text: '3s',
        click_func: () => this.sendCmd('timer3')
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
        text_size: s(20),
        text: '⚡',
        click_func: () => this.sendCmd('flash')
      })

      // 6. MID-RIGHT CONTROLS: Zoom + / -
      const rightX = SCREEN_W - (IS_SQUARE ? s(12) : s(18)) - btnSz
      createWidget(widget.BUTTON, {
        x: rightX,
        y: midY - btnSz - s(6),
        w: btnSz,
        h: btnSz,
        radius: Math.round(btnSz / 2),
        normal_color: 0x0a1322,
        press_color: 0x00a8ff,
        color: 0xffffff,
        text_size: s(26),
        text: '+',
        click_func: () => this.sendCmd('zoom_in')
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
        text_size: s(26),
        text: '-',
        click_func: () => this.sendCmd('zoom_out')
      })

      // 7. BOTTOM TRANSLUCENT CONTROL DOCK: Video Rec | BIG SHUTTER | Flip Lens
      const dockW = IS_SQUARE ? SCREEN_W - s(24) : s(252)
      const dockH = s(78)
      const dockX = Math.round((SCREEN_W - dockW) / 2)
      const dockY = SCREEN_H - dockH - (IS_SQUARE ? s(10) : s(24))

      createWidget(widget.FILL_RECT, {
        x: dockX,
        y: dockY,
        w: dockW,
        h: dockH,
        radius: Math.round(dockH / 2),
        color: 0x0a1322,
        alpha: 185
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

      const sideBtnSz = s(50)
      const shutterSz = s(64)
      const sideY = dockY + Math.round((dockH - sideBtnSz) / 2)
      const shutterY = dockY + Math.round((dockH - shutterSz) / 2)

      this.state.widgets.btnRec = createWidget(widget.BUTTON, {
        x: dockX + s(16),
        y: sideY,
        w: sideBtnSz,
        h: sideBtnSz,
        radius: Math.round(sideBtnSz / 2),
        normal_color: 0x1e293b,
        press_color: 0xff3b30,
        color: 0xff5252,
        text_size: s(18),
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
        text_size: s(26),
        text: '●',
        click_func: () => this.sendCmd('shutter')
      })

      createWidget(widget.BUTTON, {
        x: dockX + dockW - s(16) - sideBtnSz,
        y: sideY,
        w: sideBtnSz,
        h: sideBtnSz,
        radius: Math.round(sideBtnSz / 2),
        normal_color: 0x1e293b,
        press_color: 0x00a8ff,
        color: 0xffffff,
        text_size: s(16),
        text: 'FLIP',
        click_func: () => this.sendCmd('flip')
      })

      // 8. Center big countdown text (3, 2, 1)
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

      this.schedulePoll(200)
    },

    onReceivedFile(file) {
      if (!file) return
      file.on('change', (ev) => {
        if (this.state.destroyed) return
        const readyState = ev && ev.data ? ev.data.readyState : ''
        if (readyState === 'transferred' && file.filePath) {
          const params = file.params || {}
          if (params.seq) {
            this.state.frameSeq = parseInt(params.seq, 10) || this.state.frameSeq + 1
          }
          this.showCameraFrame(file.filePath)
        }
      })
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
        frameSeq: this.state.frameSeq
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
      const lens = d.lens === 'front' ? 'Depan' : 'Belakang'
      const zoom = typeof d.zoom === 'number' ? d.zoom.toFixed(1) + 'x' : '1.0x'
      const flash = String(d.flash || 'off').toUpperCase()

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

      w.metaText.setProperty(prop.TEXT, lens + ' • ' + zoom + ' • ⚡' + flash)
      w.btnFlash.setProperty(
        prop.COLOR,
        flash === 'ON' ? 0xffd60a : flash === 'AUTO' ? 0x00e5ff : 0x94a3b8
      )

      const cd = d.countdown || 0
      if (cd > 0) {
        w.countdownText.setProperty(prop.TEXT, String(cd))
        if (cd !== this.state.lastCountdown) {
          this.state.lastCountdown = cd
          this.vibrate(false)
        }
      } else {
        this.state.lastCountdown = 0
        w.countdownText.setProperty(prop.TEXT, '')
      }

      const capSeq = d.captureSeq || 0
      if (capSeq > this.state.lastCaptureSeq) {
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
      if (this.state.vibTimer) {
        clearTimeout(this.state.vibTimer)
        this.state.vibTimer = null
      }
      try {
        if (vibrator) vibrator.stop()
      } catch (e) {}
      if (this.state.camImgPath) {
        try {
          rmSync({ path: this.state.camImgPath })
        } catch (e) {}
        this.state.camImgPath = ''
      }
    }
  })
)
