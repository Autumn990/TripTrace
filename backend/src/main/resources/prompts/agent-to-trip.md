请将下面这份旅游规划文本整理为严格合法的 JSON（只输出 JSON，不要 Markdown 围栏或多余解释）。
用户原始需求：{{goal}}

规划文本：
{{agentText}}

JSON 字段要求：
{
  "title": "行程标题",
  "destination": "目的地城市名",
  "days": 3,
  "travelers": "2人",
  "budgetEstimate": 2000,
  "summary": "一句话亮点总结",
  "dayPlans": [
    {
      "dayIndex": 1,
      "theme": "当日主题",
      "items": [
        {
          "time": "09:00-11:30",
          "type": "景点|餐饮|交通|住宿|购物",
          "title": "活动名称",
          "description": "简介",
          "location": "具体地点",
          "cost": 50,
          "tip": "实用提示",
          "sourceType": "web|kb|generated",
          "sourceName": ""
        }
      ]
    }
  ],
  "budgetBreakdown": { "accommodation": 600, "food": 500, "transport": 300, "tickets": 400, "other": 200 },
  "tips": ["贴士1"]
}
