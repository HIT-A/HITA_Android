package cn.limpu.hita.data.source.web.additional

import android.annotation.SuppressLint
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.limpu.component.data.DataState
import cn.limpu.hita.data.source.web.service.AdditionalService
import cn.limpu.hita.utils.LogUtils
import org.jsoup.Jsoup
import java.text.SimpleDateFormat
import java.util.*

class AdditionalWebSource : AdditionalService {
    @SuppressLint("SimpleDateFormat")
    override fun getLectures(
        pageSize: Int,
        pageOffset: Int
    ): LiveData<DataState<List<Map<String, String>>>> {
        val ret = MutableLiveData<DataState<List<Map<String, String>>>>()
        Thread {
            val res = mutableListOf<Map<String, String>>()
            try {
                val d =
                    Jsoup.connect("http://www.hitsz.edu.cn/article/id-78.html?maxPageItems=$pageSize&keywords=&pager.offset=$pageOffset")
                        .header(
                            "User-Agent",
                            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/69.0.3497.100 Safari/537.36"
                        )
                        .header("X-Requested-With", "XMLHttpRequest")
                        .get()
                val e = d.select("ul[class^=lecture_n]")
                val ee = e.select("li")
                for (x in ee) {
                    val lecture: MutableMap<String, String> = HashMap()
                    val title = x.select("a").text()
                    val link = x.select("a").attr("href")
                    // 父容器也命中 :contains，取第 2 个匹配；字段缺失时留空而不是整页失败。
                    val bottom = x.select("div[class^=lecture_bottom]")
                    val host = bottom.select("div:contains(人)").getOrNull(1)?.text().orEmpty()
                    val place = bottom.select("div:contains(讲座地点)").getOrNull(1)?.text().orEmpty()
                    val time = bottom.select("div:contains(讲座时间)").getOrNull(1)?.text().orEmpty()

                    val releaseTime = x.select("[class=date_t]").text()
                    val view = x.select("[class=view]").text()
                    val image = x.select("img").attr("src")
                    val date = x.select("[class=date]").text().replace(" ", "")
                    val cal = try {
                        val tm = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).parse(releaseTime)!!
                        val c = Calendar.getInstance()
                        c.time = tm
                        val month = date.split("月")[0].trim().replace("月", "").toInt()
                        val day = date.split("月")[1].trim().replace("日", "").toInt()
                        c.set(Calendar.MONTH, month - 1)
                        c.set(Calendar.DAY_OF_MONTH, day)
                        "!" + c.timeInMillis.toString()
                    } catch (e: Exception) {
                        LogUtils.e("Failed to parse lecture release date", e)
                        "#$date"
                    }
                    lecture["title"] = title
                    lecture["host"] = host
                    lecture["place"] = place
                    lecture["time"] = time
                    lecture["view"] = view
                    lecture["date"] = cal
                    lecture["picture"] = image
                    lecture["link"] = link
                    res.add(lecture)
                }
                ret.postValue(DataState(res))
            } catch (e: Exception) {
                ret.postValue(DataState(DataState.STATE.FETCH_FAILED))
            }
        }.start()
        return ret
    }

    override fun getNewsMeta(link: String): LiveData<DataState<Map<String, String>>> {
        val ret = MutableLiveData<DataState<Map<String, String>>>()
        Thread {
            val m: MutableMap<String, String> = HashMap()
            try {
                val d = Jsoup.connect("http://www.hitsz.edu.cn$link").get()
                val text = d.select("[class=detail]").select("[class=edittext]").toString()
                m["text"] = text
                // 页面缺少 tip 节点时不能整条失败：浏览量取不到就留空。
                val time = d.select("[class=tip]").firstOrNull()?.text().orEmpty() + "浏览量"
                m["time"] = time
                ret.postValue(DataState(m))
            } catch (e: Exception) {
                LogUtils.e("Failed to parse news metadata", e)
                ret.postValue(DataState(DataState.STATE.FETCH_FAILED))
            }

        }.start()
        return ret
    }
}