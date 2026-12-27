import { BaseSideService } from '@zeppos/zml/base-side'

const BASE_URL = 'http://127.0.0.1:18799'
const STATUS_URL = BASE_URL + '/status'
const FRAME_URL = BASE_URL + '/frame.png'
const CMD_URL = BASE_URL + '/cmd'

let lastSentFrameSeq = -1
let transferring = false
let transferStartedAt = 0
let frameSlot = 0

AppSideService(
  BaseSideService({
    onInit() {
      console.log('Amazfit Camera Side Service initialized')
      lastSentFrameSeq = -1
      transferring = false
    },

    onRequest(req, res) {
      if (!req || !req.method) {
        res(null, { ok: false, error: 'Bad request' })
        return
      }
      if (req.method === 'GET_STATUS') {
        const watchSeq = typeof req.frameSeq === 'number' ? req.frameSeq : -1
        this.handleGetStatus(res, watchSeq)
      } else if (req.method === 'SEND_CMD') {
        this.handleSendCmd(res, String(req.action || ''))
      } else {
        res(null, { ok: false, error: 'Unknown method' })
      }
    },

    async handleGetStatus(res, watchSeq) {
      try {
        const response = await fetch({ url: STATUS_URL, method: 'GET' })
        if (response.status && response.status >= 400) {
          res(null, { ok: false, error: 'HTTP ' + response.status })
          return
        }
        const body = typeof response.body === 'string' ? JSON.parse(response.body) : response.body
        if (!body) {
          res(null, { ok: false, error: 'Respons HP kosong' })
          return
        }
        res(null, { ok: true, data: body })

        const serverSeq = typeof body.frameSeq === 'number' ? body.frameSeq : 0
        if (watchSeq === 0 && lastSentFrameSeq > 0) {
          lastSentFrameSeq = -1
        }
        const now = Date.now()
        if (transferring && now - transferStartedAt > 7000) {
          transferring = false
        }
        if (serverSeq > 0 && serverSeq > lastSentFrameSeq && !transferring) {
          this.pushFrameToWatch(serverSeq)
        }
      } catch (err) {
        const msg = err && err.message ? err.message : String(err)
        res(null, { ok: false, error: 'Buka App Kamera HP: ' + msg.slice(0, 18) })
      }
    },

    async handleSendCmd(res, action) {
      try {
        const response = await fetch({
          url: CMD_URL + '?action=' + encodeURIComponent(action),
          method: 'GET'
        })
        const body = typeof response.body === 'string' ? JSON.parse(response.body) : response.body
        res(null, { ok: true, data: body || {} })
      } catch (err) {
        res(null, { ok: false, error: 'Gagal kirim perintah' })
      }
    },

    pushFrameToWatch(seq) {
      transferring = true
      transferStartedAt = Date.now()
      frameSlot = (frameSlot + 1) % 2
      const rawName = 'cam_' + frameSlot + '.png'
      const rawPath = 'data://download/' + rawName
      const tgaPath = 'data://download/cam_' + frameSlot + '_c.png'

      const task = this.download(FRAME_URL + '?v=' + seq, {
        filePath: rawName,
        timeout: 4000
      })

      task.onSuccess = async () => {
        try {
          await this.convert({
            filePath: rawPath,
            targetFilePath: tgaPath
          })
          const sendTask = this.sendFile(tgaPath, {
            type: 'frame',
            seq: String(seq)
          })
          sendTask.on('change', (e) => {
            const st = e && e.data ? e.data.readyState : ''
            if (st === 'transferred') {
              lastSentFrameSeq = seq
              transferring = false
            } else if (st === 'error' || st === 'canceled') {
              transferring = false
            }
          })
        } catch (err) {
          transferring = false
        }
      }

      task.onFail = () => {
        transferring = false
      }
    },

    onRun() {},

    onDestroy() {
      transferring = false
    }
  })
)
