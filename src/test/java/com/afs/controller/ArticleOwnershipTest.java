package com.afs.controller;

import com.afs.dao.AdResourceMapper;
import com.afs.dao.ArticleInfoMapper;
import com.afs.dao.UserMapper;
import com.afs.dao.model.ArticleInfo;
import com.afs.dao.model.User;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ArticleOwnershipTest {
    private final ArticleController controller = new ArticleController();
    private final ArticleInfoMapper articles = mock(ArticleInfoMapper.class);
    private final UserMapper users = mock(UserMapper.class);
    private final AdResourceMapper adResources = mock(AdResourceMapper.class);

    @BeforeEach
    void setup() {
        controller.articleInfoMapper = articles;
        controller.userMapper = users;
        controller.adResourceMapper = adResources;
    }

    @Test
    void crossTenantEditAndDeleteAreForbiddenBeforeAnyMutation() {
        var alice = user("alice", "partner-a", User.CommonUser, true);
        when(users.get("alice")).thenReturn(alice);
        var article = article("art-b", "partner-b");
        when(articles.getByArticleId("art-b")).thenReturn(article);

        var edit = new ArticleController.EditBody();
        edit.setArticleId("art-b");
        edit.setTitle("tampered");
        assertForbidden(() -> controller.updateArticleInfo("alice", edit));

        var delete = new ArticleController.DelBody();
        delete.setArticleId("art-b");
        assertForbidden(() -> controller.delAd("alice", delete));

        verify(articles, never()).updateArticleInfo(any());
        verify(articles, never()).delete(anyString());
        verify(adResources, never()).archive(anyString(), anyString());
    }

    @Test
    void allArticleScopedMutationsEnforceTheSameTenantBoundary() {
        when(users.get("alice")).thenReturn(user("alice", "partner-a", User.CommonUser, true));
        when(articles.getByArticleId("art-b")).thenReturn(article("art-b", "partner-b"));

        var cancel = new ArticleController.CancelUpdateBody();
        cancel.setArticleId("art-b");
        assertForbidden(() -> controller.cancelNewVersion("alice", cancel));

        var onOff = new ArticleController.OnOffBody();
        onOff.setArticleId("art-b");
        onOff.setOnOff(0);
        assertForbidden(() -> controller.onOff("alice", onOff));

        var archive = new ArticleController.ArchiveBody();
        archive.articleId = "art-b";
        assertForbidden(() -> controller.archive("alice", archive));

        var audit = new ArticleController.AuditBody();
        audit.articleId = "art-b";
        audit.state = ArticleInfo.REJECT;
        audit.msg = "tampered";
        assertForbidden(() -> controller.audit("alice", audit));

        verify(articles, never()).updateState(anyString(), anyString());
        verify(articles, never()).delete(anyString());
        verify(articles, never()).archive(anyString(), anyString());
        verify(articles, never()).auditArticlePass(anyString(), anyString(), anyString());
        verify(articles, never()).auditArticleReject(anyString(), anyString(), anyString());
    }

    @Test
    void sameTenantAndRootCanStillOperateAndSearchOnlyReturnsAuthorizedRows() {
        when(users.get("alice")).thenReturn(user("alice", "partner-a", User.CommonUser, true));
        when(users.get("root")).thenReturn(user("root", "hq", User.RootUser, true));
        var own = article("art-a", "partner-a");
        var other = article("art-b", "partner-b");
        when(articles.getByArticleId("art-a")).thenReturn(own);
        when(articles.getByArticleId("art-b")).thenReturn(other);
        when(articles.updateArticleInfo(any())).thenReturn(1);
        when(articles.delete("art-a")).thenReturn(1);
        when(articles.delete("art-b")).thenReturn(1);
        when(articles.searchByArticleId("art-")).thenReturn(List.of(own, other));

        var edit = new ArticleController.EditBody();
        edit.setArticleId("art-a");
        edit.setTitle("allowed edit");
        assertThat(controller.updateArticleInfo("alice", edit).code).isZero();

        var deleteOwn = new ArticleController.DelBody();
        deleteOwn.setArticleId("art-a");
        assertThat(controller.delAd("alice", deleteOwn).code).isZero();

        var deleteOther = new ArticleController.DelBody();
        deleteOther.setArticleId("art-b");
        assertThat(controller.delAd("root", deleteOther).code).isZero();

        @SuppressWarnings("unchecked")
        var ownSearch = (List<java.util.Map<String, Object>>) ((java.util.Map<String, Object>) controller
                .searchArticleId("art-", "alice").data).get("list");
        assertThat(ownSearch).extracting(row -> row.get("articleId")).containsExactly("art-a");
        @SuppressWarnings("unchecked")
        var rootSearch = (List<java.util.Map<String, Object>>) ((java.util.Map<String, Object>) controller
                .searchArticleId("art-", "root").data).get("list");
        assertThat(rootSearch).hasSize(2);
    }

    private static User user(String name, String partner, int root, boolean autoArticle) {
        var user = new User();
        user.setName(name);
        user.setPartner(partner);
        user.setRoot(root);
        user.setStatus(User.StatusValid);
        user.setAutoArticle(autoArticle);
        return user;
    }

    private static ArticleInfo article(String id, String partner) {
        var article = new ArticleInfo();
        article.setArticleId(id);
        article.setPartner(partner);
        article.setState(ArticleInfo.PASS);
        return article;
    }

    private static void assertForbidden(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call)
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("无权操作")
                .satisfies(error -> assertThat(((ResponseStatusException) error).getStatus())
                        .isEqualTo(HttpStatus.FORBIDDEN));
    }
}
