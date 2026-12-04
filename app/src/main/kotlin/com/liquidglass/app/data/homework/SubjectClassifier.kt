/*
 * Ported from xuexitong-tool (https://github.com/roninVW/xuexitong-tool)
 * Original work Copyright (c) 2026 roninVW — Licensed under the MIT License.
 */
package com.liquidglass.app.data.homework

/**
 * Classifies Chaoxing course names into the 14 academic subjects defined in xuexitong-tool.
 */
object SubjectClassifier {

    private val rules: List<Pair<Subject, List<String>>> = listOf(
        Subject.MATH to listOf(
            "数学", "微积分", "线性代数", "概率", "数理统计", "离散", "复变",
            "方程", "运筹", "矩阵", "数值", "拓扑", "几何", "高数", "线代"
        ),
        Subject.CS to listOf(
            "计算机", "程序", "编程", "算法", "数据结构", "操作系统", "网络",
            "数据库", "软件", "编译", "人工智能", "机器学习", "深度学习",
            "java", "python", "c++", "c语言", "web", "信息", "组成原理",
            "体系结构", "云计算", "大数据", "安全", "密码", "前端", "移动"
        ),
        Subject.EE to listOf(
            "电路", "电子", "模拟", "数字逻辑", "信号", "通信", "电磁", "电机",
            "控制", "自动化", "单片机", "嵌入式", "微机", "传感器", "电气",
            "plc", "fpga", "eda", "电力", "高频", "光学", "光电"
        ),
        Subject.PHYSICS to listOf("物理", "力学", "热学", "声学", "量子", "相对论"),
        Subject.CHEM to listOf("化学", "化工", "材料", "高分子", "冶金", "晶体", "有机", "无机"),
        Subject.BIO to listOf("生物", "医学", "解剖", "生理", "病理", "药理", "基因", "细胞", "生态", "临床", "护理"),
        Subject.MECH to listOf("机械", "制造", "制图", "cad", "土木", "建筑", "结构", "工程", "车辆", "航空", "航天", "流体"),
        Subject.ENGLISH to listOf("英语", "日语", "法语", "德语", "俄语", "韩语", "外语", "口语", "听力", "翻译", "雅思", "托福"),
        Subject.POLITICS to listOf(
            "思想", "政治", "马克", "毛概", "习概", "纲要", "近现代史", "形势",
            "政策", "道德", "法治", "军事", "国情", "党史", "马原", "思修",
            "近代史", "概论"
        ),
        Subject.ECON to listOf("经济", "金融", "会计", "管理", "市场", "营销", "财务", "法律", "法学", "贸易", "统计", "商业", "审计", "税务"),
        Subject.ART to listOf("文学", "历史", "哲学", "艺术", "音乐", "美术", "设计", "美学", "心理", "社会", "新闻", "传播", "影视", "书法", "写作", "语文"),
        Subject.PE to listOf("体育", "篮球", "足球", "羽毛球", "乒乓", "游泳", "健美", "武术", "网球", "排球", "田径", "瑜伽", "太极"),
        Subject.CAREER to listOf("就业", "创业", "职业", "实习", "实训", "创新", "劳动", "安全教育", "心理健康", "大学生")
    )

    fun classify(courseName: String): Subject {
        val lower = courseName.lowercase()
        for ((subject, keywords) in rules) {
            if (keywords.any { lower.contains(it) }) return subject
        }
        return Subject.OTHER
    }
}
