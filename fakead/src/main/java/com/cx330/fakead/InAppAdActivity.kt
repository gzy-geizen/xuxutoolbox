package com.cx330.fakead

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/** 测试桩：模拟「App 内弹窗广告」，用于端到端验证内广跳过链路。 */
class InAppAdActivity : Activity() {

    private lateinit var popup: FrameLayout
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#FFF7F1E6"))
        }

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(40, 40, 40, 40)
        }
        column.addView(TextView(this).apply {
            text = "这是内容页（测试内广）"
            textSize = 24f
            setTextColor(Color.parseColor("#FF3B2F2F"))
            gravity = Gravity.CENTER
        })
        column.addView(Button(this).apply {
            text = "显示弹窗"
            setOnClickListener {
                popup.visibility = FrameLayout.VISIBLE
                status.text = "弹窗已显示"
            }
        })
        status = TextView(this).apply {
            text = "等待弹窗"
            textSize = 18f
            gravity = Gravity.CENTER
        }
        column.addView(status)
        root.addView(
            column,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { gravity = Gravity.CENTER },
        )

        popup = FrameLayout(this).apply {
            visibility = FrameLayout.GONE
            setBackgroundColor(Color.parseColor("#99000000"))
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(60, 60, 60, 60)
            setBackgroundColor(Color.WHITE)
        }
        card.addView(TextView(this).apply {
            text = "广告"
            textSize = 22f
            setTextColor(Color.BLACK)
            gravity = Gravity.CENTER
        })
        card.addView(Button(this).apply {
            text = "关闭广告"
            setOnClickListener {
                popup.visibility = FrameLayout.GONE
                status.text = "已关闭"
            }
        })
        popup.addView(
            card,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { gravity = Gravity.CENTER },
        )
        root.addView(
            popup,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        setContentView(root)
    }
}
