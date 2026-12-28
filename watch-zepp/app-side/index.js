import { BaseSideService } from '@zeppos/zml/base-side'

const BASE_URL = 'http://127.0.0.1:18799'
const STATUS_URL = BASE_URL + '/status'
const FRAME_URL = BASE_URL + '/frame.png'
const REVIEW_URL = BASE_URL + '/review.png'
const CMD_URL = BASE_URL + '/cmd'

let lastSentFrameSeq = -1
let lastSentReviewSeq = -1
let transferring = false
let transferStartedAt = 0
let frameSlot = 0

AppSideService(
  BaseSideService({
    onInit() {
      console.log('Amazfit Camera Side Service initialized')
      lastSentFrameSeq = -1
      lastSentReviewSeq = -1
      transferring = false
    },

    onRequest(req, res) {
      if (!req || !req.method) {
        res(null, { ok: false, error: 'Bad request' })
        return
      }
      if (req.method === 'GET_STATUS') {
        const watchSeq = typeof req.frameSeq === 'number' ? req.frameSeq : -1
        const watchRevSeq = typeof req.reviewSeq === 'number' ? req.reviewSeq : -1
        this.handleGetStatus(res, watchSeq, watchRevSeq)
      } else if (req.method === 'SEND_CMD') {
        this.handleSendCmd(res, req)
      } else {
        res(null, { ok: false, error: 'Unknown method' })
      }
    },

    async handleGetStatus(res, watchSeq, watchRevSeq) {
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
        const serverRevSeq = typeof body.reviewSeq === 'number' ? body.reviewSeq : 0
        if (watchSeq === 0 && lastSentFrameSeq > 0) {
          lastSentFrameSeq = -1
        }
        if (lastSentReviewSeq === -1 && watchRevSeq === 0) {
          lastSentReviewSeq = serverRevSeq
        }
        const now = Date.now()
        if (transferring && now - transferStartedAt > 7000) {
          transferring = false
        }
        if (serverRevSeq > 0 && serverRevSeq > lastSentReviewSeq && !transferring) {
          this.pushImageToWatch(REVIEW_URL + '?v=' + serverRevSeq, 'review', serverRevSeq)
        } else if (serverSeq > 0 && serverSeq > lastSentFrameSeq && !transferring) {
          this.pushImageToWatch(FRAME_URL + '?v=' + serverSeq, 'frame', serverSeq)
        }
      } catch (err) {
        const msg = err && err.message ? err.message : String(err)
        res(null, { ok: false, error: 'Buka App Kamera HP: ' + msg.slice(0, 18) })
      }
    },

    async handleSendCmd(res, req) {
      try {
        const action = String(req.action || '')
        let url = CMD_URL + '?action=' + encodeURIComponent(action)
        if (action === 'tap' && typeof req.x === 'number' && typeof req.y === 'number') {
          url += '&x=' + req.x.toFixed(3) + '&y=' + req.y.toFixed(3)
        }
        const response = await fetch({ url, method: 'GET' })
        const body = typeof response.body === 'string' ? JSON.parse(response.body) : response.body
        res(null, { ok: true, data: body || {} })
      } catch (err) {
        res(null, { ok: false, error: 'Gagal kirim perintah' })
      }
    },

    pushImageToWatch(url, type, seq) {
      transferring = true
      transferStartedAt = Date.now()
      frameSlot = (frameSlot + 1) % 2
      const rawName = (type === 'review' ? 'rev_' : 'cam_') + frameSlot + '.png'
      const rawPath = 'data://download/' + rawName
      const tgaPath = 'data://download/' + (type === 'review' ? 'rev_' : 'cam_') + frameSlot + '_c.png'

      const task = this.download(url, {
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
            type: type,
            seq: String(seq)
          })
          sendTask.on('change', (e) => {
            const st = e && e.data ? e.data.readyState : ''
            if (st === 'transferred') {
              if (type === 'review') {
                lastSentReviewSeq = seq
              } else {
                lastSentFrameSeq = seq
              }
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
