package pn.torn.goldeneye.torn.model.torn.auction;

import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.util.StringUtils;
import org.springframework.web.util.UriComponentsBuilder;
import pn.torn.goldeneye.base.torn.TornReqParamV2;

import java.util.List;
import java.util.Map;

/**
 * Torn当前在拍拍卖行请求参数
 *
 * @author Bai
 * @version 1.9.9
 * @since 2026.12.08
 */
public class TornOngoingAuctionDTO implements TornReqParamV2 {
    /**
     * 拍卖行v2接口路径
     */
    private static final String URI = "/market/auctionhouse";
    /**
     * 单页拉取上限
     */
    private static final int DEFAULT_LIMIT = 100;

    /**
     * 本页透传的查询参数
     */
    private final MultiValueMap<String, String> queryParams;

    /**
     * 构造在拍拍卖行首页请求参数。
     */
    public TornOngoingAuctionDTO() {
        MultiValueMap<String, String> params = new LinkedMultiValueMap<>(4);
        params.put("cat", List.of("ongoing"));
        params.put("limit", List.of(String.valueOf(DEFAULT_LIMIT)));
        params.put("sort", List.of("ASC"));
        this.queryParams = params;
    }

    /**
     * 根据上一页响应中的 {@code _metadata.links.next} 构造下一页请求参数。
     *
     * @param nextUrl Torn API 返回的下一页链接
     */
    private TornOngoingAuctionDTO(String nextUrl) {
        MultiValueMap<String, String> parsed = UriComponentsBuilder.fromUriString(nextUrl).build().getQueryParams();
        MultiValueMap<String, String> params = new LinkedMultiValueMap<>(parsed.size() + 1);
        for (Map.Entry<String, List<String>> entry : parsed.entrySet()) {
            String key = entry.getKey();
            if ("key".equalsIgnoreCase(key) || "comment".equalsIgnoreCase(key)) {
                continue;
            }
            params.put(key, List.copyOf(entry.getValue()));
        }
        this.queryParams = params;
    }

    /**
     * 从下一页链接构造翻页请求对象。
     *
     * @param nextUrl 下一页完整链接或相对链接
     * @return 下一页请求对象；链接为空时返回 null
     */
    public static TornOngoingAuctionDTO fromNextUrl(String nextUrl) {
        if (!StringUtils.hasText(nextUrl)) {
            return null;
        }
        return new TornOngoingAuctionDTO(nextUrl);
    }

    @Override
    public String uri() {
        return URI;
    }

    @Override
    public boolean needFactionAccess() {
        return false;
    }

    @Override
    public MultiValueMap<String, String> buildReqParam() {
        MultiValueMap<String, String> copy = new LinkedMultiValueMap<>(queryParams.size() + 1);
        queryParams.forEach((key, values) -> copy.put(key, List.copyOf(values)));
        return copy;
    }
}
